package com.wludy.rolithax.launcher.ui.settings

import com.wludy.rolithax.launcher.data.model.SERVER_PROPERTIES_SCHEMA
import com.wludy.rolithax.launcher.data.model.ServerSettings
import com.wludy.rolithax.launcher.shared.DaemonException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** server.properties 页面读写所需的最小仓储契约，便于用假仓储覆盖读取失败/404 分支。 */
internal interface ServerPropertiesRepository {
    suspend fun getSettings(instanceId: Long): Result<ServerSettings>

    suspend fun fileContent(instanceId: Long, path: String): Result<String>

    suspend fun saveFileContent(instanceId: Long, path: String, content: String): Result<String>
}

data class ServerPropertiesUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val missing: Boolean = false,
    val path: String = "server.properties",
    val values: Map<String, String> = emptyMap(),
    val saving: Boolean = false,
    /** 保存成功的时间戳：界面据此把当前内容记为新的未修改基线。 */
    val savedAt: Long = 0L,
) {
    /** 读取失败或正在加载时禁止保存，避免把空表单/旧数据写回磁盘。 */
    val canSave: Boolean get() = !loading && !saving && error == null
}

/**
 * server.properties 的读取/保存状态机。
 *
 * 只有确认的 404/NotFound 才视为“文件不存在，可创建”；超时、断网、鉴权或其他错误
 * 必须保留上一次成功读取的值并展示错误，绝不能把读取失败当成可以覆盖原文件的空表单。
 */
internal class ServerPropertiesLoader(
    private val instanceId: Long,
    private val repositoryProvider: suspend () -> ServerPropertiesRepository,
) {
    private val _state = MutableStateFlow(ServerPropertiesUiState())
    val state = _state.asStateFlow()

    private val _message = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val message = _message.asSharedFlow()

    suspend fun load() {
        _state.update { it.copy(loading = true, error = null) }
        val repository = try {
            repositoryProvider()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            showReadError(error)
            return
        }
        // 1. 从实例设置拿 server.properties 路径
        val path = repository.getSettings(instanceId).getOrNull()
            ?.serverPropertiesPath
            ?.takeIf { it.isNotBlank() }
            ?: "server.properties"

        // 2. 读文件内容；读取失败不能丢掉上次的值
        repository.fileContent(instanceId, path).fold(
            onSuccess = { content ->
                _state.update {
                    it.copy(
                        loading = false,
                        error = null,
                        path = path,
                        values = parseServerProperties(content),
                        missing = false,
                    )
                }
            },
            onFailure = { error ->
                if (error.isFileNotFound()) {
                    // 仅确认 404：允许填写并创建新文件
                    _state.update {
                        it.copy(
                            loading = false,
                            error = null,
                            path = path,
                            values = emptyMap(),
                            missing = true,
                        )
                    }
                } else {
                    showReadError(error, path)
                }
            },
        )
    }

    fun setValue(key: String, value: String) {
        _state.update { s -> s.copy(values = s.values + (key to value)) }
    }

    suspend fun save() {
        val snapshot = _state.value
        if (snapshot.saving || !snapshot.canSave) return
        _state.update { it.copy(saving = true) }
        val repository = try {
            repositoryProvider()
        } catch (cancelled: CancellationException) {
            _state.update { it.copy(saving = false) }
            throw cancelled
        } catch (error: Exception) {
            _message.tryEmit("保存失败：${error.message ?: "未知错误"}")
            _state.update { it.copy(saving = false) }
            return
        }
        repository.saveFileContent(instanceId, snapshot.path, renderServerProperties(snapshot.values)).fold(
            onSuccess = { msg ->
                _message.tryEmit(msg)
                _state.update {
                    it.copy(
                        saving = false,
                        missing = false,
                        savedAt = System.currentTimeMillis(),
                    )
                }
            },
            onFailure = { error ->
                _message.tryEmit("保存失败：${error.message ?: "未知错误"}")
                _state.update { it.copy(saving = false) }
            },
        )
    }

    private fun showReadError(error: Throwable, path: String? = null) {
        val detail = error.message?.takeIf { it.isNotBlank() } ?: "未知错误"
        _state.update { current ->
            current.copy(
                loading = false,
                error = "读取 server.properties 失败：$detail",
                missing = false,
                path = path ?: current.path,
                // values 保持上次成功读取的内容，不因失败被清空
            )
        }
    }
}

/** 只有 Daemon 明确返回 404（HTTP 或业务码）才认定为文件不存在。 */
internal fun Throwable.isFileNotFound(): Boolean =
    generateSequence(this) { it.cause }.any { cause ->
        cause is DaemonException && (cause.httpStatus == 404 || cause.businessCode == 404)
    }

internal fun parseServerProperties(content: String): Map<String, String> {
    val map = mutableMapOf<String, String>()
    content.lineSequence().forEach { line ->
        val t = line.trim()
        if (t.isEmpty() || t.startsWith("#")) return@forEach
        val idx = t.indexOf('=')
        if (idx != -1) {
            map[t.substring(0, idx).trim()] = t.substring(idx + 1).trim()
        }
    }
    return map
}

internal fun renderServerProperties(map: Map<String, String>): String {
    val definedKeys = SERVER_PROPERTIES_SCHEMA.map { it.key }
    val sb = StringBuilder()
    sb.append("#Minecraft server properties\n")
    definedKeys.forEach { k -> if (map.containsKey(k)) sb.append("$k=${map[k]}\n") }
    map.keys.forEach { k -> if (k !in definedKeys) sb.append("$k=${map[k]}\n") }
    return sb.toString()
}
