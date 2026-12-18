package com.wludy.rolithax.launcher.data.localengine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class LocalServerRuntimeStartTest {

    private class FakeEngine(
        override val kind: EngineKind = EngineKind.IN_PROCESS,
        private val startAction: suspend (FakeEngine) -> Boolean,
    ) : LocalEngine {
        private val _running = MutableStateFlow(false)
        override val running: StateFlow<Boolean> = _running.asStateFlow()
        override val logs: Flow<LocalEngineLine> = emptyFlow()
        override val exitCode: Int? = null
        override var onExit: ((Int) -> Unit)? = null
        var startCalls = 0
        var stopCalls = 0
        var closeLogsCalls = 0

        override fun closeLogs() {
            closeLogsCalls++
        }

        override suspend fun start(): Boolean {
            startCalls++
            return startAction(this)
        }

        override fun sendCommand(command: String): Boolean = true

        override fun stop() {
            stopCalls++
        }

        fun setRunning(value: Boolean) {
            _running.value = value
        }

        /** 模拟服务端自然退出（onExit 回调）。 */
        fun finish(code: Int = 0) {
            if (_running.value) {
                _running.value = false
                onExit?.invoke(code)
            }
        }
    }

    private class RecordingEnvironment(engine: LocalEngine) {
        val foregroundStarts = AtomicInteger()
        val foregroundStops = AtomicInteger()
        val wakeAcquires = AtomicInteger()
        val wakeReleases = AtomicInteger()
        val refreshCalls = AtomicInteger()

        val environment = LocalServerEnvironment(
            engineFactory = { engine },
            startForeground = { foregroundStarts.incrementAndGet() },
            stopForeground = { foregroundStops.incrementAndGet() },
            acquireWakeLock = { wakeAcquires.incrementAndGet() },
            releaseWakeLock = { wakeReleases.incrementAndGet() },
            refreshJvmState = { refreshCalls.incrementAndGet() },
        )
    }

    private fun freshWorkDir(): File = File("runtime-audit-${UUID.randomUUID()}")

    @Test
    fun cancellationBeforeEngineStartsCleansUpEngineStateWakelockAndForegroundService() = runBlocking {
        val workDir = freshWorkDir()
        val entered = CompletableDeferred<Unit>()
        val engine = FakeEngine { self ->
            // 模拟 Shizuku staging 等可取消挂起：尚未真正启动服务端就收到取消
            entered.complete(Unit)
            awaitCancellation()
        }
        val hooks = RecordingEnvironment(engine)
        val job = launch(Dispatchers.Default) {
            LocalServerRuntime.startWithEnvironment(
                workDir = workDir,
                serverName = "demo",
                keepAlive = true,
                initialLogs = emptyList(),
                environment = hooks.environment,
            )
        }
        try {
            withTimeout(5_000) { entered.await() }
            job.cancelAndJoin()

            assertTrue("取消必须传播到调用方", job.isCancelled)
            assertFalse("未启动成功的引擎不能留下 running=true", LocalServerRuntime.running.value)
            assertEquals("未启动成功必须清理 currentDirName", "", LocalServerRuntime.currentDirName)
            assertNull("未启动成功必须清理 activeKind/engine", LocalServerRuntime.activeKind)
            assertFalse("失败清理后不能再被视为启动中/运行中", LocalServerRuntime.isRunningOrStarting(workDir.name))
            assertFalse("失败清理后不能再被视为正在启动", LocalServerRuntime.isStarting())
            assertEquals("未运行时不应调用 stop", 0, engine.stopCalls)
            assertEquals("失败日志收集应结束", 1, engine.closeLogsCalls)
            assertEquals("必须停止前台服务", 1, hooks.foregroundStops.get())
            assertEquals("必须释放唤醒锁", 1, hooks.wakeReleases.get())
        } finally {
            engine.finish(0)
            engine.setRunning(false)
            // 若实现回归导致残留运行态，这里兜底清理，避免污染后续测试
            if (LocalServerRuntime.running.value) {
                LocalServerRuntime.stop()
            }
        }
    }

    @Test
    fun cancellationAfterEngineStartedKeepsConsistentRunningStateInsteadOfGhostState() = runBlocking {
        val workDir = freshWorkDir()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = FakeEngine { self ->
            // 模拟进程内 JVM 的阻塞 start：取消无法中断；服务端已经在运行后才返回
            self.setRunning(true)
            entered.complete(Unit)
            withContext(NonCancellable) { release.await() }
            true
        }
        val hooks = RecordingEnvironment(engine)
        val job = launch(Dispatchers.Default) {
            LocalServerRuntime.startWithEnvironment(
                workDir = workDir,
                serverName = "demo",
                keepAlive = true,
                initialLogs = emptyList(),
                environment = hooks.environment,
            )
        }
        try {
            withTimeout(5_000) { entered.await() }
            job.cancel()
            release.complete(Unit)
            job.join()

            assertTrue("取消必须传播到调用方", job.isCancelled)
            assertTrue("引擎实际已运行时 running 必须为 true，不能留下幽灵未启动态", LocalServerRuntime.running.value)
            assertEquals(workDir.name, LocalServerRuntime.currentDirName)
            assertEquals(EngineKind.IN_PROCESS, LocalServerRuntime.activeKind)
            assertTrue(LocalServerRuntime.isRunningOrStarting(workDir.name))
            assertFalse("启动完成（虽被取消）后不应仍标记启动中", LocalServerRuntime.isStarting())
            assertEquals("运行中必须保留前台服务", 0, hooks.foregroundStops.get())
            assertEquals("运行中必须保留唤醒锁", 0, hooks.wakeReleases.get())
            assertEquals("运行中不应调用 stop", 0, engine.stopCalls)

            // 之后服务端自然退出时，仍应正确释放资源并复位运行态
            engine.finish(0)
            assertFalse(LocalServerRuntime.running.value)
            assertEquals("退出后应释放唤醒锁", 1, hooks.wakeReleases.get())
            assertEquals("退出后应停止前台服务", 1, hooks.foregroundStops.get())
        } finally {
            engine.finish(0)
            engine.setRunning(false)
        }
    }

    @Test
    fun exceptionDuringStartCleansUpStateAndReleasesResources() = runBlocking {
        val workDir = freshWorkDir()
        val engine = FakeEngine { throw IllegalStateException("Shizuku binder died") }
        val hooks = RecordingEnvironment(engine)
        val result = LocalServerRuntime.startWithEnvironment(
            workDir = workDir,
            serverName = "demo",
            keepAlive = true,
            initialLogs = emptyList(),
            environment = hooks.environment,
        )

        assertTrue("启动异常应转为 Result.failure 而不是让 ViewModel 崩溃", result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals("Shizuku binder died", result.exceptionOrNull()?.message)
        assertFalse(LocalServerRuntime.running.value)
        assertEquals("", LocalServerRuntime.currentDirName)
        assertEquals("", LocalServerRuntime.currentServerName)
        assertNull("异常后必须清理 engine", LocalServerRuntime.activeKind)
        assertFalse(LocalServerRuntime.isRunningOrStarting(workDir.name))
        assertFalse(LocalServerRuntime.isStarting())
        assertEquals("应停止前台服务", 1, hooks.foregroundStops.get())
        assertEquals("应释放唤醒锁", 1, hooks.wakeReleases.get())
        assertEquals("失败日志收集应结束", 1, engine.closeLogsCalls)
        assertEquals(0, engine.stopCalls)
        assertEquals(
            "清理 currentDirName 后，失败日志仍必须归属到原实例目录",
            workDir.name,
            LocalServerRuntime.consoleOutput.value.directory,
        )
    }

    @Test
    fun startReturningFalseCleansUpEngineStateAndReleasesResources() = runBlocking {
        val workDir = freshWorkDir()
        val engine = FakeEngine { false }
        val hooks = RecordingEnvironment(engine)
        val result = LocalServerRuntime.startWithEnvironment(
            workDir = workDir,
            serverName = "demo",
            keepAlive = true,
            initialLogs = emptyList(),
            environment = hooks.environment,
        )

        assertTrue(result.isFailure)
        assertEquals("启动失败，详见日志", result.exceptionOrNull()?.message)
        assertFalse(LocalServerRuntime.running.value)
        assertEquals("", LocalServerRuntime.currentDirName)
        assertEquals("", LocalServerRuntime.currentServerName)
        assertNull("失败后必须清理 engine", LocalServerRuntime.activeKind)
        assertFalse(LocalServerRuntime.isRunningOrStarting(workDir.name))
        assertFalse(LocalServerRuntime.isStarting())
        assertEquals("应停止前台服务", 1, hooks.foregroundStops.get())
        assertEquals("应释放唤醒锁", 1, hooks.wakeReleases.get())
        assertEquals("失败日志收集应结束", 1, engine.closeLogsCalls)
    }

    @Test
    fun successfulStartPublishesRunningStateAndExitReleasesResources() = runBlocking {
        val workDir = freshWorkDir()
        val engine = FakeEngine { self ->
            self.setRunning(true)
            true
        }
        val hooks = RecordingEnvironment(engine)
        try {
            val result = LocalServerRuntime.startWithEnvironment(
                workDir = workDir,
                serverName = "demo",
                keepAlive = true,
                initialLogs = listOf("booting"),
                environment = hooks.environment,
            )

            assertTrue("启动成功应返回 success: ${result.exceptionOrNull()}", result.isSuccess)
            assertTrue(LocalServerRuntime.running.value)
            assertEquals(workDir.name, LocalServerRuntime.currentDirName)
            assertEquals("demo", LocalServerRuntime.currentServerName)
            assertEquals(EngineKind.IN_PROCESS, LocalServerRuntime.activeKind)
            assertTrue(LocalServerRuntime.isRunningOrStarting(workDir.name))
            assertFalse(LocalServerRuntime.isStarting())
            assertEquals(1, engine.startCalls)
            assertEquals(1, hooks.foregroundStarts.get())
            assertEquals(1, hooks.wakeAcquires.get())
            assertEquals(0, hooks.foregroundStops.get())
            assertEquals(0, hooks.wakeReleases.get())
            assertEquals(0, engine.stopCalls)

            engine.finish(0)
            assertFalse(LocalServerRuntime.running.value)
            assertEquals("自然退出后应释放唤醒锁", 1, hooks.wakeReleases.get())
            assertEquals("自然退出后应停止前台服务", 1, hooks.foregroundStops.get())
        } finally {
            engine.finish(0)
            engine.setRunning(false)
        }
    }
}
