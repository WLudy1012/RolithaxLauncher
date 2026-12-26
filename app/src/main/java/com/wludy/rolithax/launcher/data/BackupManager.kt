package com.wludy.rolithax.launcher.data

import android.content.Context
import android.net.Uri
import com.wludy.rolithax.launcher.data.localengine.InstanceStorage
import com.wludy.rolithax.launcher.data.localengine.LocalInstanceAccess
import com.wludy.rolithax.launcher.data.localengine.LocalInstanceStore
import com.wludy.rolithax.launcher.data.localengine.LocalStorage
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

data class BackupImportSummary(val instances: Int, val files: Int)

class BackupManager(
    context: Context,
    private val settingsStore: SettingsStore,
) {
    private val app = context.applicationContext
    private val archive = BackupArchive(File(app.filesDir, "theme"), LocalStorage::publicStorageGranted)

    suspend fun export(uri: Uri, password: CharArray): Result<Unit> = runBackup("导出", password) {
        val settings = settingsStore.settingsFlow.first()
        val encrypted = File.createTempFile("backup-", ".part", app.cacheDir)
        try {
            encrypted.outputStream().use { archive.write(it, password, settings, LocalInstanceStore.directories(app)) }
            currentCoroutineContext().ensureActive()
            val output = app.contentResolver.openOutputStream(uri, "wt") ?: error("无法写入目标文件")
            output.use { sink -> encrypted.inputStream().use { it.copyTo(sink, BUFFER_BYTES) } }
            Unit
        } finally {
            encrypted.delete()
        }
    }

    suspend fun import(uri: Uri, password: CharArray): Result<BackupImportSummary> = runBackup("导入", password) {
        check(!settingsStore.settingsFlow.first().daemonDecodeFailed) { "原有连接未能读取，请先在连接管理中重试" }
        val staging = File(app.cacheDir, "backup-import-${UUID.randomUUID()}")
        check(staging.mkdir()) { "无法创建备份临时目录" }
        try {
            val input = app.contentResolver.openInputStream(uri) ?: error("无法读取备份文件")
            val content = input.use { archive.read(it, password, staging) }
            currentCoroutineContext().ensureActive()
            commit(staging, content)
            BackupImportSummary(content.instances.size, content.files)
        } finally {
            staging.deleteRecursively()
        }
    }

    private suspend fun <T> runBackup(label: String, password: CharArray, block: suspend () -> T): Result<T> =
        withContext(Dispatchers.IO) {
            try {
                require(password.size >= MIN_PASSWORD_LENGTH) { "备份口令至少需要 $MIN_PASSWORD_LENGTH 个字符" }
                Result.success(LocalInstanceAccess.archive { block() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogger.w("Backup", "${label}失败", error)
                Result.failure(error)
            }
        }

    private suspend fun commit(staging: File, content: BackupContent) {
        val settings = content.settings
        val importedRoot = File(staging, "instances")
        val prepared = content.instances.map { (storage, dirName) ->
            if (storage == InstanceStorage.PUBLIC) require(LocalStorage.publicStorageGranted()) { "当前设备未授予公共目录权限" }
            val source = File(importedRoot, "${storage.key}/$dirName").canonicalFile
            val root = LocalStorage.serversDir(app, storage).canonicalFile
            val target = File(root, dirName)
            require(target.canonicalFile == target && target.parentFile == root) { "导入目标路径越界" }
            require(!LocalStorage.existsServerDir(app, dirName)) { "设备上已存在同名实例（可能位于另一存储位置）：$dirName" }
            val temporary = File(root, ".rolithax-import-${UUID.randomUUID()}")
            ImportDirectory(source, target, temporary)
        }
        val committed = mutableListOf<File>()
        try {
            prepared.forEach { item ->
                currentCoroutineContext().ensureActive()
                item.temporary.parentFile?.mkdirs()
                check(item.temporary.mkdir()) { "无法创建实例临时目录" }
                item.source.walkTopDown().onFail { _, error -> throw error }.forEach { file ->
                    currentCoroutineContext().ensureActive()
                    if (file.isFile) file.copyTo(File(item.temporary, file.relativeTo(item.source).path), bufferSize = BUFFER_BYTES)
                }
            }
            prepared.forEach { item ->
                currentCoroutineContext().ensureActive()
                require(!LocalStorage.existsServerDir(app, item.target.name)) { "设备上已存在同名实例：${item.target.name}" }
                require(item.temporary.renameTo(item.target)) { "无法提交实例：${item.target.name}" }
                committed += item.target
            }

            val themeDir = File(app.filesDir, "theme")
            val stagedLight = File(staging, "theme/background_light")
            val stagedDark = File(staging, "theme/background_dark")
            themeDir.mkdirs()
            val lightTarget = File(themeDir, "background_light_${UUID.randomUUID()}.image")
            val darkTarget = File(themeDir, "background_dark_${UUID.randomUUID()}.image")
            try {
                if (stagedLight.isFile) stagedLight.copyTo(lightTarget)
                if (stagedDark.isFile) stagedDark.copyTo(darkTarget)
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    settingsStore.update { current ->
                        check(!current.daemonDecodeFailed) { "连接配置读取失败，已取消恢复" }
                        current.copy(
                            daemons = settings.daemons,
                            activeDaemonId = settings.activeDaemonId,
                            themeMode = settings.themeMode,
                            themeBrightness = settings.themeBrightness,
                            seedColor = settings.seedColor,
                            glassAlpha = settings.glassAlpha,
                            lightBackgroundPath = lightTarget.takeIf { it.isFile }?.absolutePath.orEmpty(),
                            darkBackgroundPath = darkTarget.takeIf { it.isFile }?.absolutePath.orEmpty(),
                            updateChannel = settings.updateChannel,
                            localMinMemMb = settings.localMinMemMb,
                            localMaxMemMb = settings.localMaxMemMb,
                            localJvmArgs = settings.localJvmArgs,
                            localKeepAlive = settings.localKeepAlive,
                            localKeepScreenOn = settings.localKeepScreenOn,
                            localUseSerialGc = settings.localUseSerialGc,
                            localUseShizuku = false,
                        )
                    }
                }
            } catch (error: Throwable) {
                lightTarget.delete()
                darkTarget.delete()
                throw error
            }
        } catch (error: Throwable) {
            committed.forEach { it.deleteRecursively() }
            throw error
        } finally {
            prepared.forEach { it.temporary.deleteRecursively() }
        }
    }

    private data class ImportDirectory(val source: File, val target: File, val temporary: File)
    private companion object {
        const val MIN_PASSWORD_LENGTH = 8
        const val BUFFER_BYTES = 64 * 1024
    }
}
