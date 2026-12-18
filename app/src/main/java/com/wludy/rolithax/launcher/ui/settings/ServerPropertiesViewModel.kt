package com.wludy.rolithax.launcher.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wludy.rolithax.launcher.RolithaxApplication
import com.wludy.rolithax.launcher.data.InstanceRepository
import com.wludy.rolithax.launcher.data.ServerRef
import com.wludy.rolithax.launcher.data.ensureRepository
import com.wludy.rolithax.launcher.data.model.ServerSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

class ServerPropertiesViewModel(
    application: Application,
    /** 目标实例：[ServerRef.daemonId] 决定操作哪台服务端（去主连接）。 */
    private val ref: ServerRef,
) : AndroidViewModel(application) {

    private val container = getApplication<RolithaxApplication>().container

    /**
     * 目标 Daemon 的连接：首次访问发生在 load 的仓储提供器里。
     * 服务端已被删除时退化为未配置仓储（返回错误而不是崩溃）。
     */
    private val loader = ServerPropertiesLoader(ref.remoteIdOrNull ?: -1L) {
        InstanceRepositoryPropertiesRepository(
            container.ensureRepository(ref.daemonId) ?: InstanceRepository(),
        )
    }

    val state = loader.state
    val message = loader.message

    private var loadJob: Job? = null

    init {
        load()
    }

    fun load() {
        val previous = loadJob
        loadJob = viewModelScope.launch {
            // 串行化重试，防止旧读取的迟到结果覆盖新结果。
            previous?.cancelAndJoin()
            loader.load()
        }
    }

    fun setValue(key: String, value: String) = loader.setValue(key, value)

    fun save() {
        if (!state.value.canSave) return
        viewModelScope.launch { loader.save() }
    }
}

/** 将 [InstanceRepository] 适配为 server.properties 页面使用的最小接口。 */
private class InstanceRepositoryPropertiesRepository(
    private val repository: InstanceRepository,
) : ServerPropertiesRepository {
    override suspend fun getSettings(instanceId: Long): Result<ServerSettings> = repository.getSettings(instanceId)

    override suspend fun fileContent(instanceId: Long, path: String): Result<String> = repository.fileContent(instanceId, path)

    override suspend fun saveFileContent(instanceId: Long, path: String, content: String): Result<String> =
        repository.saveFileContent(instanceId, path, content)
}
