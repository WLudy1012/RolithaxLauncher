package com.wludy.rolithax.launcher.ui.servers

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.cachedIn
import com.wludy.rolithax.launcher.RolithaxApplication
import com.wludy.rolithax.launcher.data.AppSettings
import com.wludy.rolithax.launcher.data.ManagedServer
import com.wludy.rolithax.launcher.data.ServerRef
import com.wludy.rolithax.launcher.data.ensureRepository
import com.wludy.rolithax.launcher.data.localengine.LocalInstanceStore
import com.wludy.rolithax.launcher.data.model.ResourceInstallBatchRequest
import com.wludy.rolithax.launcher.data.model.ResourceInstallItemRequest
import com.wludy.rolithax.launcher.data.resources.ALL_PROVIDERS_ID
import com.wludy.rolithax.launcher.data.resources.CURSEFORGE_PROVIDER_ID
import com.wludy.rolithax.launcher.data.resources.LocalResourceInstaller
import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceCatalog
import com.wludy.rolithax.launcher.data.resources.ResourceFilter
import com.wludy.rolithax.launcher.data.resources.ResourceIssue
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceRepository
import com.wludy.rolithax.launcher.data.resources.ResourceResolution
import com.wludy.rolithax.launcher.data.resources.ResourceResolver
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import com.wludy.rolithax.launcher.data.resources.resourceSearchLoaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ResourceBrowseFilters(val gameVersion: String, val loader: String)

data class ResourceCenterUiState(
    val loadingTargets: Boolean = true,
    val servers: List<ManagedServer> = emptyList(),
    val selectedServerKey: String? = null,
    val gameVersion: String = "",
    val loader: String = "",
    val browseFilters: ResourceBrowseFilters? = null,
    val category: String = "mod",
    val providerId: String = ALL_PROVIDERS_ID,
    val query: String = "",
    val serverOnly: Boolean = true,
    val cores: List<ResourceProject> = emptyList(),
    val cart: List<ResourceCartEntry> = emptyList(),
    val resolvedCart: List<ResourceCartEntry> = emptyList(),
    val detailProject: ResourceProject? = null,
    val detailLoading: Boolean = false,
    val detailError: String? = null,
    val showTargetPicker: Boolean = false,
    val showCart: Boolean = false,
    val issues: List<ResourceIssue> = emptyList(),
    val cartValidated: Boolean = false,
    val validatingCart: Boolean = false,
    val installing: Boolean = false,
    val installProgress: Float = 0f,
    val installMessage: String = "",
    val message: String? = null,
) {
    val browseGameVersion: String get() = browseFilters?.gameVersion ?: gameVersion
    val browseLoader: String get() = (browseFilters?.loader ?: loader)
        .takeIf { (providerId != CURSEFORGE_PROVIDER_ID || browseGameVersion.isNotBlank()) && resourceSearchLoaders(category, it).isNotEmpty() }
        .orEmpty()
    val blocked: Boolean get() = issues.any { it.severity == ResourceIssue.Severity.BLOCKING }
    val autoAdded: List<ResourceCartEntry> get() {
        val roots = cart.mapTo(mutableSetOf()) { it.providerId.lowercase() to it.project.id }
        return resolvedCart.filter { (it.providerId.lowercase() to it.project.id) !in roots }
    }
}

class ResourceCenterViewModel(application: Application) : AndroidViewModel(application) {
    private val container = getApplication<RolithaxApplication>().container
    private val repository: ResourceRepository = container.resourceRepository
    private val installer = LocalResourceInstaller()
    private val filter = MutableStateFlow(ResourceFilter(type = "mod", serverOnly = true, providerId = ALL_PROVIDERS_ID))
    private val resolver = ResourceResolver(object : ResourceCatalog {
        override suspend fun project(providerId: String, projectId: String): ResourceProject? =
            repository.loadProject(providerId, projectId)

        override suspend fun versions(providerId: String, project: ResourceProject, filter: ResourceFilter): List<ResourceVersion> =
            repository.versionsFor(project, filter)

        override suspend fun projectIdForVersion(providerId: String, versionId: String): String? =
            repository.projectIdForVersion(providerId, versionId)
    })
    private var searchJob: Job? = null
    private var installJob: Job? = null
    private var resolveJob: Job? = null
    private var resolveRequestId = 0L
    private var detailJob: Job? = null
    private var detailRequestId = 0L
    private var serverSelectionJob: Job? = null
    private var serverSelectionId = 0L
    private var remoteInstall: Pair<com.wludy.rolithax.launcher.data.InstanceRepository, String>? = null

    private val _state = MutableStateFlow(ResourceCenterUiState())
    val state = _state.asStateFlow()
    val curseForgeApiKeyConfigured = container.settingsStore.curseForgeApiKeyConfigured

    @OptIn(ExperimentalCoroutinesApi::class)
    val projects = filter.flatMapLatest(repository::projects).cachedIn(viewModelScope)

    init {
        loadTargets()
        loadMslCores()
    }

    fun setProvider(providerId: String) {
        if (providerId == _state.value.providerId) return
        closeDetail()
        _state.update {
            val category = if (providerId == CURSEFORGE_PROVIDER_ID) "mod" else it.category
            it.copy(providerId = providerId, category = category)
        }
        updateFilter()
    }

    suspend fun saveCurseForgeApiKey(value: String): String? = try {
        container.settingsStore.setCurseForgeApiKey(value)
        null
    } catch (error: CancellationException) {
        throw error
    } catch (error: IllegalArgumentException) {
        error.message ?: "API Key 格式不正确"
    } catch (_: Exception) {
        "无法保存 CurseForge API Key"
    }

    fun setCategory(type: String) {
        _state.update { it.copy(category = type) }
        updateFilter()
    }

    fun setServerOnly(enabled: Boolean) {
        _state.update { it.copy(serverOnly = enabled) }
        updateFilter()
    }

    fun setBrowseFilters(filters: ResourceBrowseFilters?) {
        closeDetail()
        _state.update { it.copy(browseFilters = filters) }
        updateFilter()
    }

    fun setSearch(value: String) {
        _state.update { it.copy(query = value) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(320)
            updateFilter()
        }
    }

    fun showTargetPicker() {
        if (_state.value.installing) return
        _state.update { it.copy(showTargetPicker = true) }
    }

    fun hideTargetPicker() = _state.update { it.copy(showTargetPicker = false) }

    fun selectServer(server: ManagedServer) {
        if (_state.value.installing) return
        val ref = server.ref ?: return
        closeDetail()
        closeCart()
        val selectionId = ++serverSelectionId
        serverSelectionJob?.cancel()
        serverSelectionJob = viewModelScope.launch {
            val (version, loader) = if (ref.isLocal) {
                withContext(Dispatchers.IO) {
                    val meta = LocalInstanceStore.load(getApplication(), ref.instanceId)
                    meta?.coreVersion.orEmpty() to loaderFor(meta?.core.orEmpty())
                }
            } else {
                parseVersion(server.detail) to loaderFor(server.detail)
            }
            if (selectionId != serverSelectionId) return@launch
            _state.update {
                it.copy(
                    selectedServerKey = server.key,
                    gameVersion = version,
                    loader = loader,
                    showTargetPicker = false,
                    cart = emptyList(),
                    resolvedCart = emptyList(),
                    issues = emptyList(),
                    cartValidated = false,
                    validatingCart = false,
                    message = if (it.cart.isNotEmpty()) "已切换目标实例" else it.message,
                )
            }
            resolveRequestId++
            resolveJob?.cancel()
            updateFilter()
            refreshCart(server.key)
        }
    }

    fun openProject(project: ResourceProject) {
        val requestId = ++detailRequestId
        detailJob?.cancel()
        _state.update {
            it.copy(
                detailProject = project,
                detailLoading = true,
                detailError = null,
                message = null,
            )
        }
        detailJob = viewModelScope.launch {
            try {
                val enriched = repository.details(project)
                if (requestId != detailRequestId) return@launch
                val current = _state.value.detailProject ?: return@launch
                if (current.id != project.id || current.providerId != project.providerId) return@launch
                _state.update { it.copy(detailProject = enriched, detailLoading = false, detailError = null) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (requestId != detailRequestId) return@launch
                _state.update {
                    it.copy(
                        detailLoading = false,
                        detailError = error.message?.takeIf(String::isNotBlank) ?: "加载详情失败，请稍后重试",
                    )
                }
            }
        }
    }

    fun retryDetail() {
        _state.value.detailProject?.let(::openProject)
    }

    fun closeDetail() {
        detailJob?.cancel()
        detailRequestId++
        _state.update {
            it.copy(
                detailProject = null,
                detailLoading = false,
                detailError = null,
            )
        }
    }

    fun addProjectToCart(project: ResourceProject) {
        val current = _state.value
        if (current.validatingCart || current.installing) {
            _state.update { it.copy(message = "正在解析或安装，请稍候") }
            return
        }
        val targetKey = current.selectedServerKey
        if (targetKey == null) {
            _state.update { it.copy(message = "先选择要安装资源的实例") }
            return
        }
        val providerId = project.providerId?.takeIf(String::isNotBlank)
            ?: current.providerId.takeIf { it != ALL_PROVIDERS_ID }
        if (providerId == null) {
            _state.update { it.copy(message = "无法确定资源来源") }
            return
        }
        if (providerId == CURSEFORGE_PROVIDER_ID && ServerRef.fromCatalogKey(targetKey)?.isLocal != true) {
            _state.update { it.copy(message = "CurseForge 模组目前支持安装到本机实例；请选择本机目标或使用 Modrinth 来源") }
            return
        }
        _state.update { it.copy(cartValidated = false, issues = emptyList(), resolvedCart = emptyList()) }
        viewModelScope.launch {
            try {
                repository.addToCart(targetKey, project.copy(providerId = providerId))
                val cart = repository.cart(targetKey)
                _state.update {
                    if (it.selectedServerKey == targetKey) {
                        // 购物清单已变化：之前基于旧清单的自动解析结果必须失效，避免安装旧集合或漏装新项。
                        it.copy(
                            cart = cart,
                            resolvedCart = emptyList(),
                            issues = emptyList(),
                            cartValidated = false,
                            message = "已加入安装清单：${project.name}",
                        )
                    } else it
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _state.update { it.copy(message = "加入清单失败：${error.message ?: "未知错误"}") }
            }
        }
    }

    fun removeFromCart(providerId: String, projectId: String) {
        if (_state.value.validatingCart || _state.value.installing) return
        val key = _state.value.selectedServerKey ?: return
        _state.update { it.copy(cartValidated = false, issues = emptyList(), resolvedCart = emptyList()) }
        viewModelScope.launch {
            try {
                repository.removeFromCart(key, providerId, projectId)
                val cart = repository.cart(key)
                _state.update {
                    if (it.selectedServerKey == key) {
                        it.copy(cart = cart, resolvedCart = emptyList(), issues = emptyList(), cartValidated = false)
                    } else it
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _state.update { it.copy(message = "移除失败：${error.message ?: "未知错误"}") }
            }
        }
    }

    fun reviewCart() {
        if (_state.value.validatingCart || _state.value.installing) return
        val snapshot = _state.value
        if (snapshot.cart.isEmpty()) {
            _state.update { it.copy(showCart = true) }
            return
        }
        val targetKey = snapshot.selectedServerKey ?: run {
            _state.update { it.copy(showCart = true, message = "先选择要安装资源的实例") }
            return
        }
        val targetIssues = targetMetadataIssues(snapshot, snapshot.cart)
        if (targetIssues.isNotEmpty()) {
            resolveRequestId++
            resolveJob?.cancel()
            _state.update {
                it.copy(
                    showCart = true,
                    validatingCart = false,
                    cartValidated = true,
                    resolvedCart = emptyList(),
                    issues = targetIssues,
                    message = null,
                )
            }
            return
        }
        val requestId = ++resolveRequestId
        resolveJob?.cancel()
        _state.update {
            it.copy(
                showCart = true,
                validatingCart = true,
                cartValidated = false,
                issues = emptyList(),
                resolvedCart = emptyList(),
                message = null,
            )
        }
        resolveJob = viewModelScope.launch {
            try {
                val resolution = repository.resolveCart(snapshot.cart, snapshot.gameVersion, snapshot.loader)
                if (requestId != resolveRequestId) return@launch
                if (_state.value.selectedServerKey != targetKey || _state.value.cart != snapshot.cart) {
                    _state.update { it.copy(validatingCart = false, cartValidated = false) }
                    return@launch
                }
                _state.update {
                    it.copy(
                        resolvedCart = resolution.entries,
                        issues = resolution.issues,
                        validatingCart = false,
                        cartValidated = true,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (requestId != resolveRequestId) return@launch
                _state.update {
                    it.copy(
                        validatingCart = false,
                        cartValidated = false,
                        message = "自动解析失败：${error.message ?: "未知错误"}",
                    )
                }
            }
        }
    }

    fun closeCart() {
        if (_state.value.installing) return
        resolveRequestId++
        resolveJob?.cancel()
        _state.update { it.copy(showCart = false, validatingCart = false) }
    }

    fun installCart() {
        if (installJob?.isActive == true || _state.value.validatingCart) return
        val snapshot = _state.value
        val target = snapshot.selectedServerKey?.let(ServerRef::fromCatalogKey)
        if (target == null) {
            _state.update { it.copy(message = "先选择要安装资源的实例") }
            return
        }
        if (snapshot.cart.isEmpty()) {
            _state.update { it.copy(message = "购物清单为空") }
            return
        }
        if (!target.isLocal && snapshot.cart.any { it.providerId == CURSEFORGE_PROVIDER_ID }) {
            _state.update { it.copy(message = "请移除清单中的 CurseForge 模组，或选择本机实例安装") }
            return
        }
        val targetIssues = targetMetadataIssues(snapshot, snapshot.cart)
        if (targetIssues.isNotEmpty()) {
            _state.update {
                it.copy(
                    showCart = true,
                    installing = false,
                    validatingCart = false,
                    cartValidated = true,
                    resolvedCart = emptyList(),
                    issues = targetIssues,
                    message = "目标实例信息不完整，未开始安装",
                )
            }
            return
        }
        resolveRequestId++
        resolveJob?.cancel()
        installJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    installing = true,
                    validatingCart = true,
                    installProgress = 0f,
                    installMessage = "正在解析版本、依赖与冲突…",
                    showCart = true,
                    message = null,
                )
            }
            try {
                if (_state.value.selectedServerKey != target.catalogKey || _state.value.cart != snapshot.cart) {
                    _state.update { it.copy(installing = false, validatingCart = false, installMessage = "") }
                    return@launch
                }
                val resolution = if (snapshot.cartValidated && snapshot.resolvedCart.isNotEmpty()) {
                    ResourceResolution(snapshot.resolvedCart, snapshot.issues)
                } else {
                    val resolved = repository.resolveCart(snapshot.cart, snapshot.gameVersion, snapshot.loader)
                    if (_state.value.selectedServerKey != target.catalogKey || _state.value.cart != snapshot.cart) {
                        _state.update { it.copy(installing = false, validatingCart = false, installMessage = "") }
                        return@launch
                    }
                    _state.update {
                        it.copy(
                            resolvedCart = resolved.entries,
                            issues = resolved.issues,
                            cartValidated = true,
                            validatingCart = false,
                        )
                    }
                    resolved
                }
                if (resolution.issues.any { it.severity == ResourceIssue.Severity.BLOCKING } || resolution.entries.isEmpty()) {
                    _state.update {
                        it.copy(
                            installing = false,
                            validatingCart = false,
                            installMessage = "",
                            message = if (resolution.entries.isEmpty()) "没有可安装的兼容版本，请查看清单说明" else "自动解析发现冲突或缺少必需依赖，请查看清单说明",
                        )
                    }
                    return@launch
                }
                _state.update { it.copy(installProgress = 0f, installMessage = "准备安装", validatingCart = false) }
                val installed = if (target.isLocal) {
                    installer.install(getApplication(), target, resolution.entries) { progress, message ->
                        _state.update { it.copy(installProgress = progress, installMessage = message) }
                    }
                } else {
                    installRemote(target, snapshot, resolution.entries)
                }
                repository.clearCart(target.catalogKey)
                val cart = repository.cart(target.catalogKey)
                _state.update {
                    if (it.selectedServerKey == target.catalogKey) {
                        it.copy(
                            installing = false,
                            validatingCart = false,
                            showCart = false,
                            cart = cart,
                            resolvedCart = emptyList(),
                            issues = emptyList(),
                            cartValidated = false,
                            message = "已安装 ${installed.size} 个文件",
                        )
                    } else {
                        it.copy(installing = false, validatingCart = false, showCart = false)
                    }
                }
            } catch (cancelled: CancellationException) {
                _state.update { it.copy(installing = false, validatingCart = false, installMessage = "正在取消操作") }
                throw cancelled
            } catch (error: Throwable) {
                _state.update {
                    it.copy(
                        installing = false,
                        validatingCart = false,
                        installMessage = "",
                        message = "安装失败：${error.message ?: "未知错误"}",
                    )
                }
            } finally {
                remoteInstall = null
            }
        }
    }

    fun cancelInstall() {
        resolveRequestId++
        installJob?.cancel()
        val activeRemote = remoteInstall
        if (activeRemote != null) {
            viewModelScope.launch { activeRemote.first.cancelResourceInstall(activeRemote.second) }
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    private suspend fun installRemote(target: ServerRef, current: ResourceCenterUiState, entries: List<ResourceCartEntry>): List<String> {
        val instanceId = target.remoteIdOrNull ?: error("Daemon 实例编号无效")
        val daemon = container.ensureRepository(target.daemonId) ?: error("Daemon 尚未连接")
        val request = ResourceInstallBatchRequest(
            instanceId = instanceId,
            gameVersion = current.gameVersion,
            loader = current.loader,
            items = entries.map { entry ->
                ResourceInstallItemRequest(entry.project.id, entry.version.id, entry.project.type, entry.providerId)
            },
        )
        val task = daemon.installResources(request).getOrThrow()
        remoteInstall = daemon to task.id
        var result = task
        var polls = 0
        while (result.status == "running" && polls++ < MAX_REMOTE_POLLS) {
            delay(900)
            result = daemon.resourceInstallTask(task.id).getOrThrow()
            _state.update {
                it.copy(
                    installProgress = result.progress / 100f,
                    installMessage = result.message.ifBlank { "Daemon 正在安装" },
                )
            }
        }
        check(result.status == "completed") { result.message.ifBlank { "Daemon 资源安装失败" } }
        return result.installedFiles
    }

    private fun loadTargets() {
        viewModelScope.launch {
            val settings = runCatching { container.settingsStore.settingsFlow.first() }.getOrDefault(AppSettings())
            val servers = runCatching { container.serverCatalog.load(settings).servers }.getOrDefault(emptyList())
            _state.update { it.copy(loadingTargets = false, servers = servers) }
            if (servers.size == 1) selectServer(servers.first())
        }
    }

    private fun loadMslCores() {
        viewModelScope.launch {
            val cores = repository.mslApiServerCores()
            _state.update { it.copy(cores = cores) }
        }
    }

    private fun refreshCart(key: String) {
        viewModelScope.launch {
            val cart = repository.cart(key)
            _state.update { if (it.selectedServerKey == key) it.copy(cart = cart) else it }
        }
    }

    private fun targetMetadataIssues(state: ResourceCenterUiState, entries: List<ResourceCartEntry>): List<ResourceIssue> {
        val ids = entries.mapTo(linkedSetOf()) { it.project.id }
        val issues = mutableListOf<ResourceIssue>()
        if (state.gameVersion.isBlank()) {
            issues += ResourceIssue(
                ResourceIssue.Severity.BLOCKING,
                "目标实例缺少 Minecraft 版本信息，无法自动选择兼容版本；请先确认实例核心版本后重试。",
                ids,
            )
        }
        val needsLoader = entries.any { it.project.type in setOf("mod", "plugin", "modpack") }
        if (needsLoader && state.loader.isBlank()) {
            issues += ResourceIssue(
                ResourceIssue.Severity.BLOCKING,
                "目标实例缺少加载器信息（如 Fabric/Forge/Paper），无法自动选择模组/插件/整合包版本。",
                ids,
            )
        }
        return issues
    }

    private fun updateFilter() {
        val state = _state.value
        filter.value = ResourceFilter(
            type = state.category,
            query = state.query.trim(),
            gameVersion = state.browseGameVersion,
            loader = state.browseLoader,
            serverOnly = state.serverOnly && state.providerId != CURSEFORGE_PROVIDER_ID,
            providerId = state.providerId,
        )
    }

    private fun parseVersion(value: String): String = Regex("1\\.\\d+(?:\\.\\d+)?|26\\.\\d+(?:\\.\\d+)?")
        .find(value)?.value.orEmpty()

    private fun loaderFor(value: String): String {
        val text = value.lowercase()
        return when {
            "neoforge" in text -> "neoforge"
            "fabric" in text -> "fabric"
            "quilt" in text -> "quilt"
            "forge" in text -> "forge"
            "folia" in text -> "folia"
            "purpur" in text -> "purpur"
            "paper" in text -> "paper"
            "spigot" in text -> "spigot"
            "bukkit" in text -> "bukkit"
            "velocity" in text -> "velocity"
            "waterfall" in text -> "waterfall"
            "bungeecord" in text -> "bungeecord"
            "sponge" in text -> "sponge"
            else -> ""
        }
    }

    companion object {
        private const val MAX_REMOTE_POLLS = 6000
    }
}
