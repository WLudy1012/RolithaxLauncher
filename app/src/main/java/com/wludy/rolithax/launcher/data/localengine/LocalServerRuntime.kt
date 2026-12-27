package com.wludy.rolithax.launcher.data.localengine

import android.content.Context
import android.os.PowerManager
import com.wludy.rolithax.launcher.data.AppLogger
import com.wludy.rolithax.launcher.localengine.NativeVm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 本机服务端的**进程级**运行时。
 *
 * 为什么不是 ViewModel 持有：服务端跑在 App 进程内（见 LocalJvmLauncher），
 * 用户离开界面后要能继续运行、回到界面要能接着看日志，所以运行实例与日志
 * 必须挂在进程级单例上，由 `LocalServerService` 前台服务保证进程不被回收。
 */
data class LocalConsoleLine(val id: Long, val text: String, val system: Boolean = false)

data class LocalConsoleOutput(
    val directory: String = "",
    val generation: Long = 0,
    val lines: List<LocalConsoleLine> = emptyList(),
)

/**
 * 启动过程中与 Android 服务、唤醒锁、引擎构造相关的动作。
 * 抽成可注入环境后，状态机可以在 JVM 单测里用假引擎覆盖取消/异常/成功路径。
 */
internal class LocalServerEnvironment(
    val engineFactory: () -> LocalEngine,
    val startForeground: () -> Unit = {},
    val stopForeground: () -> Unit = {},
    val acquireWakeLock: () -> Unit = {},
    val releaseWakeLock: () -> Unit = {},
    val refreshJvmState: () -> Unit = {},
)

object LocalServerRuntime {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val startMutex = Mutex()
    private val lifecycleLock = Any()

    private val _consoleOutput = MutableStateFlow(LocalConsoleOutput())
    val consoleOutput = _consoleOutput.asStateFlow()
    private val lines = ArrayDeque<LocalConsoleLine>()
    private var lineId = 0L
    private var generation = 0L
    private var characters = 0
    private var publishJob: Job? = null
    private var engineLogsJob: Job? = null
    private val commandMutex = Mutex()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _jvmCreated = MutableStateFlow(false)
    val jvmCreated: StateFlow<Boolean> = _jvmCreated.asStateFlow()

    private val _startedOnce = MutableStateFlow(false)

    /** 是否已经成功启动过（用于"停止后需重启 App"的提示）。 */
    val startedOnce: StateFlow<Boolean> = _startedOnce.asStateFlow()

    @Volatile
    private var engine: LocalEngine? = null

    /** 当前控制台日志所属引擎：启动失败清空 engine 后仍需继续收集失败原因日志。 */
    @Volatile
    private var logsOwner: LocalEngine? = null

    /** 控制台输出对应的实例目录；启动失败清理 currentDirName 后仍要保留在正确目录下。 */
    private var outputDirectory: String = ""

    @Volatile
    private var appContext: Context? = null

    private const val WAKE_LOCK_TIMEOUT_MS = 30L * 60 * 1000
    private var wakeLock: PowerManager.WakeLock? = null
    private var renewal: Job? = null

    @Volatile
    var currentServerName: String = ""
        private set

    /** 当前运行实例的目录名（`rolithax/servers/<dirName>`）；未启动为空。 */
    @Volatile
    var currentDirName: String = ""
        private set

    @Volatile
    private var startingDirName: String = ""

    /** 当前引擎类型（进程内 / Shizuku exec）；null 表示尚未启动过。 */
    val activeKind: EngineKind?
        get() = engine?.kind

    fun isRunningOrStarting(dirName: String): Boolean = synchronized(lifecycleLock) {
        startingDirName == dirName || ((_running.value || engine?.running?.value == true) && currentDirName == dirName)
    }

    fun isStarting(): Boolean = synchronized(lifecycleLock) { startingDirName.isNotEmpty() }

    internal fun deleteGuarded(dirName: String, block: () -> Unit): Result<Unit> = runCatching {
        LocalInstanceAccess.write(dirName) {
            check(!isRunningOrStarting(dirName)) { "本地实例正在启动或运行，请停止后再删除" }
            block()
        }
    }

    suspend fun sendCommand(dirName: String, command: String): Boolean = commandMutex.withLock {
        val current = runningEngine(dirName) ?: return@withLock false
        val sent = withContext(Dispatchers.IO) { current.sendCommand(command) }
        if (sent) synchronized(lifecycleLock) {
            if (engine === current) appendLocked("> $command", system = true)
        }
        sent
    }

    fun append(line: String) = synchronized(lifecycleLock) { appendLocked(line, system = true) }

    private fun appendLocked(line: String, system: Boolean = false) {
        val text = if (line.length <= 8192) line else line.take(8192) + " …（已截断）"
        lines.addLast(LocalConsoleLine(++lineId, text, system))
        characters += text.length
        while (lines.size > 2000 || characters > 1_000_000) {
            characters -= lines.removeFirst().text.length
        }
        if (publishJob?.isActive == true) return
        publishJob = scope.launch {
            delay(40)
            synchronized(lifecycleLock) {
                publishJob = null
                _consoleOutput.value = LocalConsoleOutput(outputDirectory, generation, lines.toList())
            }
        }
    }

    private fun resetOutput(initialLogs: List<String>) {
        publishJob?.cancel()
        publishJob = null
        generation++
        lineId = 0L
        lines.clear()
        characters = 0
        outputDirectory = currentDirName
        _consoleOutput.value = LocalConsoleOutput(outputDirectory, generation)
        initialLogs.forEach { appendLocked(it, system = true) }
    }

    fun refreshJvmState() {
        _jvmCreated.value = NativeVm.isJvmCreated()
    }

    /**
     * 启动服务端。[keepAlive] 为 true 时同时拉起前台服务（常驻通知），
     * 使 App 退到后台/从最近任务划掉后进程仍存活、服务端不掉线。
     */
    suspend fun start(
        context: Context,
        jreHome: File,
        serverJar: File,
        workDir: File,
        serverName: String,
        minMemM: Int,
        maxMemM: Int,
        extraArgs: List<String>,
        useSerialGc: Boolean,
        keepAlive: Boolean,
        runtime: LocalJreManager.JavaRuntime = LocalJreManager.DEFAULT_RUNTIME,
        useExec: Boolean = false,
        initialLogs: List<String> = emptyList(),
    ): Result<Unit> {
        val app = context.applicationContext
        appContext = app
        val environment = LocalServerEnvironment(
            engineFactory = {
                // 引擎选择：增强模式开启且 Shizuku 已授权 → exec 子进程；否则回退进程内 JVM 基线
                val exec = useExec && ShizukuController.isReady()
                if (exec) {
                    ShizukuShellEngine(
                        context = app,
                        runtime = runtime,
                        dirName = workDir.name,
                        localInstanceDir = workDir,
                        minMemM = minMemM,
                        maxMemM = maxMemM,
                        extraArgs = extraArgs,
                        useSerialGc = useSerialGc,
                    )
                } else {
                    InProcessJvmEngine(
                        jreHome = jreHome,
                        serverJar = serverJar,
                        workDir = workDir,
                        minMemM = minMemM,
                        maxMemM = maxMemM,
                        extraArgs = extraArgs,
                        useSerialGc = useSerialGc,
                        runtime = runtime,
                    )
                }
            },
            startForeground = { LocalServerService.start(app) },
            stopForeground = { LocalServerService.stop(app) },
            acquireWakeLock = { this@LocalServerRuntime.acquireWakeLock(app) },
            releaseWakeLock = { this@LocalServerRuntime.releaseWakeLock() },
            refreshJvmState = { this@LocalServerRuntime.refreshJvmState() },
        )
        return startWithEnvironment(workDir, serverName, keepAlive, initialLogs, environment)
    }

    internal suspend fun startWithEnvironment(
        workDir: File,
        serverName: String,
        keepAlive: Boolean,
        initialLogs: List<String>,
        environment: LocalServerEnvironment,
    ): Result<Unit> {
        val reserved = synchronized(lifecycleLock) {
            if (startingDirName.isNotEmpty() || _running.value || engine?.running?.value == true) {
                false
            } else {
                startingDirName = workDir.name
                true
            }
        }
        if (!reserved) return Result.failure(IllegalStateException("已有本地实例正在启动或运行"))
        return try {
            startMutex.withLock {
                var active: LocalEngine? = null
                try {
                    val chosen = environment.engineFactory()
                    active = chosen
                    synchronized(lifecycleLock) {
                        logsOwner?.closeLogs()
                        logsOwner = chosen
                        engine = chosen
                        currentServerName = serverName
                        currentDirName = workDir.name
                        resetOutput(initialLogs)
                        engineLogsJob?.cancel()
                        engineLogsJob = scope.launch {
                            chosen.logs.collect { line ->
                                synchronized(lifecycleLock) {
                                    if (logsOwner === chosen) appendLocked(line.text, line.system)
                                }
                            }
                        }
                    }
                    chosen.onExit = { code ->
                        synchronized(lifecycleLock) {
                            if (engine === chosen) {
                                runCatching { environment.refreshJvmState() }
                                runCatching { environment.releaseWakeLock() }
                                AppLogger.i("LocalEngine", "服务端退出 rc=$code（${chosen.kind}），停止前台服务")
                                if (keepAlive) runCatching { environment.stopForeground() }
                                _running.value = false
                            }
                        }
                    }
                    // 前台服务必须在引擎启动前就位：staging/exec 可能耗时数秒，若等服务端起来后再
                    // startForegroundService，会撞上系统前台服务时限；且服务端秒退时 onExit 的 stop
                    // 会与尾部的 start 竞态（两次调用跨线程，AMS 侧顺序无保证），触发
                    // ForegroundServiceDidNotStartInTimeException 直接打崩 App。
                    if (keepAlive) {
                        runCatching { environment.startForeground() }
                            .onFailure { AppLogger.w("LocalEngine", "启动前台服务失败（不影响服务端运行）", it) }
                        runCatching { environment.acquireWakeLock() }
                            .onFailure { AppLogger.w("LocalEngine", "申请 CPU 唤醒锁失败", it) }
                    }
                    val ok = withContext(Dispatchers.IO) { chosen.start() }
                    if (!ok) {
                        cleanupFailedStart(chosen, keepAlive, environment)
                        return@withLock Result.failure(IllegalStateException("启动失败，详见日志"))
                    }
                    markStarted(chosen, environment)
                    Result.success(Unit)
                } catch (cancelled: CancellationException) {
                    active?.let { chosen ->
                        if (chosen.running.value) {
                            // 阻塞式引擎启动在取消生效前已经真正跑起来：如实记录运行态，
                            // 保留前台服务/唤醒锁，避免出现“后台在跑但运行时显示未启动”的幽灵状态。
                            markStarted(chosen, environment)
                        } else {
                            cleanupFailedStart(chosen, keepAlive, environment)
                        }
                    }
                    throw cancelled
                } catch (error: Throwable) {
                    active?.let { cleanupFailedStart(it, keepAlive, environment) }
                    Result.failure(error)
                }
            }
        } finally {
            synchronized(lifecycleLock) {
                if (startingDirName == workDir.name) startingDirName = ""
            }
        }
    }

    /** 启动真正成功（或取消前引擎已运行）：发布运行态与启动成功标记。 */
    private fun markStarted(chosen: LocalEngine, environment: LocalServerEnvironment) {
        synchronized(lifecycleLock) {
            if (engine !== chosen) return
            _running.value = chosen.running.value
            _startedOnce.value = true
        }
        runCatching { environment.refreshJvmState() }
    }

    /** 启动失败/异常/尚未起进程即取消：清理引擎与路由态，释放前台服务与唤醒锁，同时保留失败日志。 */
    private fun cleanupFailedStart(
        chosen: LocalEngine,
        keepAlive: Boolean,
        environment: LocalServerEnvironment,
    ) {
        synchronized(lifecycleLock) {
            if (engine === chosen) {
                engine = null
                currentDirName = ""
                currentServerName = ""
            }
            _running.value = false
        }
        if (chosen.running.value) runCatching { chosen.stop() }
        runCatching { chosen.closeLogs() }
        if (keepAlive) {
            runCatching { environment.releaseWakeLock() }
            runCatching { environment.stopForeground() }
        }
    }

    /** 优雅停止：向服务端 stdin 发 stop（exec 模式超时兜底 kill）。 */
    fun stop() {
        val current = engine ?: return
        requestStop(current)
    }

    fun stop(dirName: String): Boolean {
        val current = runningEngine(dirName) ?: return false
        requestStop(current)
        return true
    }

    private fun requestStop(current: LocalEngine) {
        scope.launch {
            commandMutex.withLock { withContext(Dispatchers.IO) { current.stop() } }
        }
    }

    private fun runningEngine(dirName: String): LocalEngine? = synchronized(lifecycleLock) {
        engine?.takeIf { currentDirName == dirName && it.running.value }
    }

    private fun acquireWakeLock(context: Context) = synchronized(lifecycleLock) {
        if (wakeLock?.isHeld == true) return@synchronized
        val manager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return@synchronized
        val lock = runCatching {
            manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Rolithax:LocalServer").apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }.onFailure { AppLogger.w("LocalEngine", "申请 CPU 唤醒锁失败", it) }.getOrNull() ?: return@synchronized
        wakeLock = lock
        renewal?.cancel()
        renewal = scope.launch {
            while (true) {
                delay(WAKE_LOCK_TIMEOUT_MS * 2 / 3)
                synchronized(lifecycleLock) {
                    if (wakeLock !== lock || (startingDirName.isEmpty() && engine?.running?.value != true)) return@launch
                    runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
                        .onFailure { AppLogger.w("LocalEngine", "续期 CPU 唤醒锁失败", it) }
                }
            }
        }
    }

    private fun releaseWakeLock() = synchronized(lifecycleLock) {
        renewal?.cancel()
        renewal = null
        val lock = wakeLock ?: return@synchronized
        wakeLock = null
        runCatching { if (lock.isHeld) lock.release() }
        Unit
    }

    /** 用户离开 App/任务被划掉时不做任何事：前台服务会让进程继续存活。 */
    fun detach() {
        appContext = null
    }
}
