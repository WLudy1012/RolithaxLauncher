package com.wludy.rolithax.launcher.ui.update

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wludy.rolithax.launcher.RolithaxApplication
import com.wludy.rolithax.launcher.data.AppLogger
import com.wludy.rolithax.launcher.data.AppUpdateInfo
import com.wludy.rolithax.launcher.data.UpdateChannel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

data class UpdateUiState(
    val checking: Boolean = false,
    /** 检测到的新版本（非空时 UI 弹窗展示）。 */
    val update: AppUpdateInfo? = null,
    /** 当前应用版本号，如 "1.2.16"。 */
    val currentVersion: String = "",
    val downloading: Boolean = false,
    /** 下载进度 0..1。 */
    val downloadProgress: Float = 0f,
    /** 服务端未提供 Content-Length 时为 true：进度未知，界面显示不确定进度条。 */
    val progressIndeterminate: Boolean = false,
)

class UpdateViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = getApplication<RolithaxApplication>().container.updateRepository
    private val store = getApplication<RolithaxApplication>().container.settingsStore

    private val _state = MutableStateFlow(UpdateUiState())
    val state = _state.asStateFlow()

    /** 一次性提示消息（如"已是最新版本"/检查失败）。 */
    private val _message = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val message = _message.asSharedFlow()

    /** 是否已执行过启动自动检查（避免重复弹窗）。 */
    private var autoChecked = false

    /** 启动检查失败（如断网）后的补偿重试任务：防止"断网进主页后联网"绕过强制更新。 */
    private var retryJob: Job? = null

    /** 进行中的 APK 下载任务；用于取消与状态收尾。 */
    private var downloadJob: Job? = null
    @Volatile private var downloadGeneration = 0L

    init {
        _state.update { it.copy(currentVersion = currentVersion) }
    }

    /** 当前应用版本号，如 "1.2.16"。 */
    private val currentVersion: String
        get() = runCatching {
            getApplication<Application>().packageManager
                .getPackageInfo(getApplication<Application>().packageName, 0)
                .versionName.orEmpty()
        }.getOrDefault("")

    /** 启动时自动检查。仅首次生效；失败后自动进入补偿重试，联网恢复后仍会再次检查。 */
    fun checkOnLaunch() {
        if (autoChecked) return
        autoChecked = true
        check(manual = false)
    }

    /** 手动检查更新（设置页）。 */
    fun checkManually() = check(manual = true)

    private fun check(manual: Boolean) {
        if (_state.value.checking) {
            if (manual) _message.tryEmit("正在检查更新，请稍候")
            return
        }
        _state.update { it.copy(checking = true) }
        viewModelScope.launch {
            val channel: UpdateChannel = runCatching { store.settingsFlow.first().updateChannel }
                .getOrDefault(UpdateChannel.STABLE)
            repository.checkLatest(currentVersion, channel).fold(
                onSuccess = { update ->
                    if (update != null) {
                        AppLogger.i(
                            "Update", "发现新版本 ${update.version} beta=${update.beta} force=${update.forceUpdate}"
                        )
                    }
                    _state.update {
                        it.copy(checking = false, update = update)
                    }
                    retryJob?.cancel()
                    retryJob = null
                    if (manual && update == null) {
                        _message.tryEmit(
                            "当前已是最新版本",
                        )
                    }
                },
                onFailure = { e ->
                    _state.update { it.copy(checking = false) }
                    if (manual) {
                        _message.tryEmit("检查更新失败：${e.message ?: "网络错误"}")
                    }
                    // 非手动（启动）检查失败时安排补偿重试，直到成功发现更新或用户跳过后停止
                    if (!manual && _state.value.update == null) {
                        scheduleRetry()
                    }
                },
            )
        }
    }

    /**
     * 补偿重试：每 30 秒重试一次检查，最长 20 分钟（40 次）。
     * 防止"启动时断网 → 进主页后联网"绕过强制更新：一旦联网恢复，重试会拉到新版本并弹窗。
     */
    private fun scheduleRetry() {
        if (retryJob?.isActive == true) return
        retryJob = viewModelScope.launch {
            try {
                repeat(40) {
                    delay(30_000)
                    if (_state.value.update != null) return@launch
                    // 上一轮检查还没结束：跳过本轮，不能整段退出补偿重试
                    if (_state.value.checking) return@repeat
                    check(manual = false)
                }
            } finally {
                retryJob = null
            }
        }
    }

    /** 用户选择"跳过"（关闭弹窗，本次启动不再提示）。 */
    fun skip() {
        retryJob?.cancel()
        retryJob = null
        downloadGeneration++
        downloadJob?.cancel()
        downloadJob = null
        _state.update {
            it.copy(update = null, downloading = false, downloadProgress = 0f, progressIndeterminate = false)
        }
    }

    /**
     * 应用内下载 APK 并拉起系统安装器。
     *
     * 每个候选源都带**该源自己的** SHA-256：CNB 与 GitHub 各自构建同一 tag，同名资产字节
     * 与摘要都不同，不能拿一个源的摘要去校验另一个源的文件。CNB 摘要缺失时不尝试镜像。
     * [lite] = true 时下载**不含内嵌 JRE** 的精简版（体积小，本机开服需联网下载运行时）。
     */
    fun downloadAndInstall(lite: Boolean = false) {
        val update = _state.value.update ?: return
        if (_state.value.downloading) return
        val useLite = lite && update.hasLiteVariant
        val sources = mutableListOf<UpdateSource>()
        if (useLite) {
            val cnbUrl = update.liteCnbUrl
            val cnbSha = update.liteCnbSha256
            if (cnbUrl != null && cnbSha != null) sources += UpdateSource(cnbUrl, cnbSha)
            val liteUrl = update.liteUrl
            val liteSha = update.liteSha256
            if (liteUrl != null && liteSha != null) sources += UpdateSource(liteUrl, liteSha)
        } else {
            val cnbUrl = update.cnbUrl
            val cnbSha = update.cnbSha256
            if (cnbUrl != null && cnbSha != null) sources += UpdateSource(cnbUrl, cnbSha)
            val githubSha = update.sha256
            if (githubSha != null) sources += UpdateSource(update.downloadUrl, githubSha)
        }
        val candidates = sources
            .mapNotNull { source ->
                val url = trustedUpdateUrl(source.url.toHttpUrlOrNull()) ?: return@mapNotNull null
                val sha = source.sha256.trim().lowercase()
                if (!SHA256.matches(sha)) return@mapNotNull null
                UpdateSource(url.toString(), sha)
            }
            .distinctBy { it.url }
        if (candidates.isEmpty()) {
            _message.tryEmit("发布信息缺少有效的下载地址或 SHA-256 摘要，已取消安装")
            return
        }
        _state.update { it.copy(downloading = true, downloadProgress = 0f, progressIndeterminate = false) }
        val generation = ++downloadGeneration
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val context = getApplication<Application>()
            var downloaded: File? = null
            var lastError: Throwable? = null
            try {
                for (source in candidates) {
                    _state.update { it.copy(downloadProgress = 0f, progressIndeterminate = false) }
                    try {
                        downloaded = withContext(Dispatchers.IO) {
                            ApkDownloader.download(File(context.filesDir, "apks"), source.url, source.sha256) { progress ->
                                _state.update {
                                    if (generation == downloadGeneration) it.copy(
                                        downloadProgress = progress ?: 0f,
                                        progressIndeterminate = progress == null,
                                    ) else it
                                }
                            }
                        }
                        lastError = null
                        break
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError = e
                        AppLogger.w("Update", "下载源 ${source.url.toHttpUrlOrNull()?.host} 失败（${e.javaClass.simpleName}）")
                    }
                }
            } finally {
                if (downloadJob === currentCoroutineContext()[Job]) {
                    _state.update {
                        it.copy(downloading = false, downloadProgress = 0f, progressIndeterminate = false)
                    }
                    downloadJob = null
                }
            }
            currentCoroutineContext().ensureActive()
            if (generation != downloadGeneration) return@launch
            val file = downloaded
            if (file != null) {
                AppLogger.i("Update", "APK 下载完成 ${file.length()} bytes")
                // 不清空 update：用户取消系统安装器后回到应用仍可重试，强制更新不会被绕过
                installApk(context, file)
            } else {
                AppLogger.w("Update", "所有下载源均失败（${lastError?.javaClass?.simpleName}）")
                val reason = (lastError as? IllegalStateException)?.message ?: "请检查网络或存储空间后重试"
                _message.tryEmit("APK 下载失败：$reason")
            }
        }
        downloadJob = job
        job.start()
    }

    /** 取消进行中的下载（保留更新弹窗，可重新下载）。 */
    fun cancelDownload() {
        downloadGeneration++
        downloadJob?.cancel()
        downloadJob = null
        _state.update { it.copy(downloading = false, downloadProgress = 0f, progressIndeterminate = false) }
        _message.tryEmit("已取消下载")
    }

    /** 一个下载候选：地址与该地址对应的 SHA-256 必须成对出现。 */
    private data class UpdateSource(val url: String, val sha256: String)

    /** 通过 FileProvider 拉起系统安装器。 */
    private fun installApk(context: Context, file: File) {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { e ->
                AppLogger.w("Update", "打开安装器失败", e)
                _message.tryEmit("无法打开安装器：${e.message ?: "未知错误"}")
            }
    }
}

private val SHA256 = Regex("[0-9a-f]{64}")
