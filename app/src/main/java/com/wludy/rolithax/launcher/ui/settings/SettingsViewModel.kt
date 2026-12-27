package com.wludy.rolithax.launcher.ui.settings

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wludy.rolithax.launcher.RolithaxApplication
import com.wludy.rolithax.launcher.data.AppLogger
import com.wludy.rolithax.launcher.data.AppSettings
import com.wludy.rolithax.launcher.data.DaemonStatus
import com.wludy.rolithax.launcher.data.ThemeMode
import com.wludy.rolithax.launcher.data.ThemeBrightness
import com.wludy.rolithax.launcher.data.UpdateChannel
import com.wludy.rolithax.launcher.data.localengine.LocalServerRuntime
import com.wludy.rolithax.launcher.data.schema.copySchemaBytes
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val container = getApplication<RolithaxApplication>().container
    private val store = container.settingsStore
    val loadedSettings = container.settings

    val settings = loadedSettings.filterNotNull().stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        loadedSettings.value ?: AppSettings(),
    )

    val daemonStatuses = container.daemonRegistry.statuses
    private val _refreshingConnections = MutableStateFlow(false)
    val refreshingConnections = _refreshingConnections.asStateFlow()

    fun refreshConnections() {
        if (!_refreshingConnections.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                if (settings.value.daemonDecodeFailed) store.retryDaemons()
                val current = store.settingsFlow.first()
                container.daemonRegistry.sync(current)
                coroutineScope {
                    current.daemons.forEach { daemon -> launch { container.daemonRegistry.refreshOne(daemon) } }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w("Settings", "检测 Daemon 连接失败", e)
                _message.emit("无法检测连接，请重试。")
            } finally {
                _refreshingConnections.value = false
            }
        }
    }
    private val _message = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val message = _message.asSharedFlow()

    fun clearUnreadableDaemons() {
        viewModelScope.launch {
            try {
                val cleared = store.clearUnreadableDaemons()
                _message.emit(if (cleared) "已清除失效配置，可以重新添加连接。" else "已重新读取，保留现有连接。")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                AppLogger.w("Settings", "清除失效连接配置失败", error)
                _message.emit("无法清除配置，请重试。")
            }
        }
    }

    fun setTheme(mode: ThemeMode, seedColor: Long) {
        viewModelScope.launch {
            runCatching { store.setTheme(mode, seedColor) }
                .onFailure { AppLogger.w("Settings", "保存主题失败", it) }
        }
    }

    fun setThemeBrightness(brightness: ThemeBrightness) {
        viewModelScope.launch {
            runCatching { store.setThemeBrightness(brightness) }
                .onFailure { AppLogger.w("Settings", "保存界面模式失败", it) }
        }
    }

    /** 调整毛玻璃面板不透明度（保存后全应用实时生效）。 */
    fun setGlassAlpha(alpha: Float) {
        viewModelScope.launch {
            runCatching { store.setGlassAlpha(alpha) }
                .onFailure { AppLogger.w("Settings", "保存毛玻璃透明度失败", it) }
        }
    }

    /**
     * 导入自定义背景图：拷贝进应用私有目录（filesDir/theme）后保存路径。
     * [onDone] 回传保存路径，读取/写入失败时回传 null（调用方给 Snackbar 提示）。
     */
    fun importThemeBackground(dark: Boolean, uri: Uri, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val path = try {
                withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    val dir = File(app.filesDir, "theme").apply { mkdirs() }
                    val target = File.createTempFile(if (dark) "background_dark_" else "background_light_", ".image", dir)
                    try {
                        val operation = currentCoroutineContext()
                        requireNotNull(app.contentResolver.openInputStream(uri)) { "无法读取所选图片" }.use { input ->
                            target.outputStream().use { input.copySchemaBytes(it, 16 * 1024 * 1024) { operation.ensureActive() } }
                        }
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(target.absolutePath, bounds)
                        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法识别图片格式" }
                        operation.ensureActive()
                        withContext(NonCancellable) { store.setThemeBackground(dark, target.absolutePath) }
                        target.absolutePath
                    } catch (error: Exception) {
                        target.delete()
                        throw error
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogger.w("Settings", "导入背景图失败", error)
                null
            }
            onDone(path)
        }
    }

    /** 一键恢复默认外观（清空深浅两套背景图 + 恢复默认透明度）。 */
    fun resetGlassAppearance() {
        viewModelScope.launch {
            runCatching { store.resetGlassAppearance() }
                .onFailure { AppLogger.w("Settings", "重置外观失败", it) }
        }
    }

    /** 清除指定模式的背景图（该模式回退到主题色渐变底）。 */
    fun clearThemeBackground(dark: Boolean) {
        viewModelScope.launch {
            runCatching { store.setThemeBackground(dark, "") }
                .onFailure { AppLogger.w("Settings", "清除背景图失败", it) }
        }
    }

    fun setUpdateChannel(channel: UpdateChannel) {
        viewModelScope.launch {
            runCatching { store.setUpdateChannel(channel) }
                .onFailure { AppLogger.w("Settings", "保存更新渠道失败", it) }
        }
    }

    fun exportBackup(uri: Uri, password: String) {
        viewModelScope.launch {
            if (LocalServerRuntime.running.value) {
                _message.emit("本机服务端正在运行，请先停止后再导出，以保证实例文件一致")
                return@launch
            }
            val secret = password.toCharArray()
            try {
                container.backupManager.export(uri, secret)
                    .onSuccess { _message.emit("备份导出完成") }
                    .onFailure { _message.emit("备份导出失败：${it.message ?: "未知错误"}") }
            } finally {
                secret.fill('\u0000')
            }
        }
    }

    fun importBackup(uri: Uri, password: String) {
        viewModelScope.launch {
            if (LocalServerRuntime.running.value) {
                _message.emit("本机服务端正在运行，请先停止后再导入")
                return@launch
            }
            val secret = password.toCharArray()
            try {
                container.backupManager.import(uri, secret)
                    .onSuccess {
                        runCatching { syncRegistry() }
                        _message.emit("已导入 ${it.instances} 个实例、${it.files} 个文件；请重新检查连接")
                    }
                    .onFailure { _message.emit("备份导入失败：${it.message ?: "口令错误或文件损坏"}") }
            } finally {
                secret.fill('\u0000')
            }
        }
    }

    /** 切换「默认 Daemon」（仅影响新建实例落点与主页首屏，不改变任何连接的优先级）。 */
    fun setActiveDaemon(id: String) {
        viewModelScope.launch {
            runCatching { store.setActiveDaemon(id) }
                .onFailure {
                    AppLogger.w("Settings", "保存默认 Daemon 失败", it)
                    _message.emit("未能保存默认连接。")
                }
            syncRegistry()
        }
    }

    fun removeDaemon(id: String) {
        viewModelScope.launch {
            runCatching { store.removeDaemon(id) }
                .onFailure {
                    AppLogger.w("Settings", "删除 Daemon 失败", it)
                    _message.emit("未能移除连接。")
                }
            syncRegistry()
        }
    }

    /** 把最新设置同步到连接注册表（新增/删除/改地址都在此生效，无需重启）。 */
    private suspend fun syncRegistry() {
        val settings = runCatching { store.settingsFlow.first() }.getOrNull() ?: return
        runCatching { container.daemonRegistry.sync(settings) }
            .onFailure { AppLogger.w("Settings", "同步 Daemon 连接失败", it) }
    }
}
