package com.wludy.rolithax.launcher.shared

import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.mergeKey
import com.wludy.rolithax.launcher.shared.console.ConsolePanelSnapshot
import com.wludy.rolithax.launcher.shared.console.ConsolePluginCompiler
import com.wludy.rolithax.launcher.shared.console.ConsolePluginException
import com.wludy.rolithax.launcher.shared.console.ConsolePluginSource
import com.wludy.rolithax.launcher.shared.console.ConsolePluginWorkspace
import io.ktor.client.HttpClient
import io.ktor.client.engine.winhttp.WinHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class WindowsDaemonSession(
    baseUrl: String,
    private val apiKey: String,
    allowHttp: Boolean,
    allowSelfSigned: Boolean,
) : WindowsSession {
    private val endpoint = normalizeDaemonUrl(baseUrl, allowHttp)
    private val http = HttpClient(WinHttp) {
        followRedirects = false
        engine { sslVerify = !allowSelfSigned }
    }
    private val client = DaemonClient(endpoint, apiKey, http, allowHttp)
    private val console = DaemonConsole(endpoint, apiKey, http, allowHttp)
    private val monitor = DaemonSystemMonitor(endpoint, apiKey, http, allowHttp)
    private val creation = DaemonCreationProgress(endpoint, apiKey, http, allowHttp)
    private val publicHttp = lazy { HttpClient(WinHttp) { followRedirects = false } }
    private val resourceCenter = lazy { ResourceCenterV2Client(publicHttp.value) }
    private val scopeJob = SupervisorJob()
    private val scope = CoroutineScope(scopeJob + Dispatchers.Default)
    private val streams = Mutex()
    private val consoleLock = Mutex()
    private var consoleJob: Job? = null
    private var consoleEpoch = 0L
    private var consoleOwner: ConsoleOwner? = null
    private var monitorJob: Job? = null
    private var creationJob: Job? = null
    private var consoleState = ConsoleBuffer()
    private val monitorState = MutableStateFlow(MonitorSnapshot())
    private val creationState = MutableStateFlow(JsonObject(emptyMap()))

    override suspend fun close() {
        scopeJob.cancelAndJoin()
        consoleLock.withLock {
            consoleOwner?.workspace?.close()
            consoleOwner = null
        }
        client.close()
        http.close()
        if (resourceCenter.isInitialized()) resourceCenter.value.close()
        if (publicHttp.isInitialized()) publicHttp.value.close()
    }

    override fun redact(message: String): String = if (apiKey.isEmpty()) message else message.replace(apiKey, "***")

    override suspend fun call(operation: String, args: JsonObject): JsonElement? = with(client) {
        when (operation) {
            "status" -> statusPayload() as? JsonObject ?: throw DaemonException("Daemon 未返回有效状态")
            "instances" -> listInstancesPayload() as? JsonArray ?: throw DaemonException("Daemon 未返回实例列表")
            "instance" -> instanceInfoPayload(args.id)
            "action" -> {
                val action = args.requiredString("action")
                require(action in setOf("start", "stop", "restart", "forceExit", "backup", "agreeEula?true")) { "不支持的实例操作" }
                actionWithMessage(args.id, action)?.let(::JsonPrimitive)
            }
            "deleteInstance" -> deleteInstanceWithMessage(args.id, args.flag("deleteFiles"))?.let(::JsonPrimitive)
            "createInstance" -> JsonPrimitive(createInstance(json.decodeFromJsonElement<DaemonCreateRequest>(args)))
            "cancelCreation" -> cancelCreationWithMessage(args.requiredString("serverId"), args.flag("cleanupFiles"))?.let(::JsonPrimitive)
            "javaList" -> javaListPayload(args.flag("refresh"))
            "settings" -> instanceSettings(args.id)
            "saveSettings" -> {
                val settings = args["settings"] as? JsonObject ?: throw IllegalArgumentException("缺少实例设置")
                validateMemory(settings)
                updateInstanceSettingsResponse(args.id, settings).message?.let(::JsonPrimitive)
            }
            "files" -> listFilesPayload(args.id, args.string("path").orEmpty())
            "readFile" -> JsonPrimitive(fileContent(args.id, args.requiredString("path")))
            "saveFile" -> saveFileContentWithMessage(args.id, args.requiredString("path"), args.string("content").orEmpty())?.let(::JsonPrimitive)
            "mkdir" -> createDirectory(args.id, args.string("path").orEmpty(), args.requiredString("name"))?.let(::JsonPrimitive)
            "renameFile" -> renameRemoteFile(args.id, args.requiredString("oldPath"), args.requiredString("newPath"))?.let(::JsonPrimitive)
            "deleteFiles" -> deleteRemoteFiles(args.id, args.strings("paths")).message?.let(::JsonPrimitive)
            "downloadFile" -> downloadToWindows(args.id, args.requiredString("path"), args.requiredString("localPath")).let { null }
            "uploadFile" -> uploadFromWindows(args.id, args.string("path").orEmpty(), args.requiredString("localPath"), args.requiredString("name")).let { null }
            "consoleStart" -> buildJsonObject { put("streamEpoch", startConsole(args.id)) }
            "consolePoll" -> pollConsole(args)
            "consoleSend" -> sendConsoleCommand(args).let { null }
            "consoleStop" -> stopConsole().let { null }
            "consolePanelInspect" -> inspectConsolePlugin(args)
            "consolePanelInspectFull" -> Json.encodeToJsonElement(ConsolePluginCompiler.compile(args.pluginSource()))
            "consolePanelPrepareIntent" -> consoleLock.withLock {
                val action = requireConsoleOwner(args).workspace.prepareAction(
                    args.requiredString("actionId"), requireNotNull(args.number("packageRevision")),
                )
                Json.encodeToJsonElement(action)
            }
            "consolePanelResult" -> consoleLock.withLock {
                val owner = requireConsoleOwner(args)
                if (owner.workspace.result(args.requiredString("eventType"), args["result"] as? JsonObject
                        ?: JsonObject(emptyMap()), requireNotNull(args.number("packageRevision")))) {
                    owner.panel = owner.workspace.snapshot()
                }
                Json.encodeToJsonElement(owner.panel)
            }
            "schemaCapabilities" -> schemaCapabilities()
            "schemaLayout" -> schemaLayout(args.id)
            "schemaPreflight" -> schemaPreflight(
                args.id, args.requiredString("kind"), args.requiredString("target"), args.string("commandProbeId"),
            )
            "schemaTasks" -> schemaTasks(args.id)
            "schemaRunTask" -> streams.withLock {
                val task = consoleLock.withLock {
                    requireConsoleOwner(args).workspace.prepareAction(
                        args.requiredString("actionId"), requireNotNull(args.number("packageRevision")),
                    )?.takeIf { it.kind == "host-task" }?.taskId
                }
                require(task != null && task == args.requiredString("taskId")) { "未授权此宿主机任务" }
                schemaRunTask(args.id, task)
            }
            "consolePanelImport" -> changeConsolePlugin(args, restore = false)
            "consolePanelRestore" -> changeConsolePlugin(args, restore = true)
            "consolePanelPrepareAction" -> JsonPrimitive(prepareConsolePanelAction(args))
            "consolePanelAction" -> sendConsolePanelAction(args).let { null }
            "monitorStart" -> startMonitor().let { null }
            "monitorPoll" -> monitorState.value.payload()
            "monitorStop" -> stopMonitor().let { null }
            "creationStart" -> startCreation(args.requiredString("serverId")).let { null }
            "creationPoll" -> creationState.value
            "creationStop" -> stopCreation().let { null }
            "users" -> adminUserListPayload()
            "frps" -> frpListPayload()
            "createUser" -> adminCreateUserWithMessage(args)?.let(::JsonPrimitive)
            "updateUser" -> adminUpdateUserWithMessage(args.requiredString("id"), JsonObject(args - "id"))?.let(::JsonPrimitive)
            "deleteUser" -> adminDeleteUserWithMessage(args.requiredString("id"))?.let(::JsonPrimitive)
            "profile" -> currentUserPayload()
            "updateProfile" -> updateSelfWithMessage(args)?.let(::JsonPrimitive)
            "pluginsMods" -> json.encodeToJsonElement(listPluginsMods(args.id, args.requiredString("mode")))
            "setPluginsMods" -> setPluginsMods(args.id, args.requiredString("mode"), args.requiredString("action"), args.strings("targets")).let { null }
            "resourceSearch" -> searchResources(args, paged = false)
            "resourceSearchPage" -> searchResources(args, paged = true)
            "resourceDetail" -> resourceCenter.value.detail(args.projectPlaceholder())
                .resourceJson(includeFullDescription = true)
            "resourceResolve" -> resolveResources(args)
            "resourceInstallResolved" -> json.encodeToJsonElement(installResolvedResources(args))
            "resourceTask" -> json.encodeToJsonElement(resourceTask(args.requiredString("taskId")))
            "resourceCancel" -> cancelResourceTask(args.requiredString("taskId")).let { null }
            "pair" -> DaemonClient(endpoint, "", http, endpoint.startsWith("http://", true)).let { anonymous ->
                try {
                    anonymous.postResponse("api/plugin/mslx-plugin-rolithax/pair/redeem", args.toString()).data
                } catch (error: DaemonException) {
                    throw DaemonException("配对失败，请检查配对码和插件状态", error.httpStatus, error.businessCode)
                } finally {
                    anonymous.close()
                }
            }
            else -> throw IllegalArgumentException("未知操作")
        }
    }

    private suspend fun searchResources(args: JsonObject, paged: Boolean): JsonElement {
        val limit = args.number("limit")?.toInt()?.coerceIn(1, 100) ?: 30
        val offsets = if (paged) (args["offsets"] as? JsonObject)?.let {
            Json.decodeFromJsonElement<Map<String, Int>>(it)
        } else null
        val page = resourceCenter.value.searchPage(
            query = args.string("query").orEmpty().trim(),
            type = args.requiredString("type"),
            gameVersion = args.string("gameVersion").orEmpty().trim(),
            loader = args.string("loader").orEmpty().trim(),
            providerId = args.string("providerId").orEmpty(),
            limit = if (paged) limit else maxOf(limit, AGGREGATE_PER_PROVIDER_LIMIT),
            serverOnly = args.flag("serverOnly"),
            offsets = offsets,
        )
        val projects = if (paged) page.projects else page.projects.take(limit)
        val items = JsonArray(projects.map { it.resourceJson(includeFullDescription = false) })
        if (!paged) return items
        return buildJsonObject {
            put("projects", items)
            put("nextOffsets", Json.encodeToJsonElement(page.nextOffsets))
            put("unavailable", Json.encodeToJsonElement(page.unavailable))
        }
    }

    private suspend fun resolveResources(args: JsonObject): JsonElement {
        val entries = args.objects("items").map { item ->
            val provider = item.string("providerId").orEmpty().trim().lowercase()
                .ifEmpty { ResourceCenterV2Client.PROVIDER_MODRINTH }
            val project = item.projectPlaceholder(requireType = true)
            ResourceCartEntry(project, ResourceCenterV2Client.autoVersion(), provider)
        }
        val resolution = resourceCenter.value.resolve(
            entries,
            args.string("gameVersion").orEmpty().trim(),
            args.string("loader").orEmpty().trim(),
        )
        return buildJsonObject {
            put("blocked", resolution.blocked)
            put("entries", JsonArray(resolution.entries.map { entry ->
                buildJsonObject {
                    put("projectId", entry.project.id)
                    put("projectName", entry.project.name)
                    put("type", entry.project.type)
                    put("providerId", entry.providerId)
                    put("versionId", entry.version.id)
                    put("versionName", entry.version.name)
                    put("versionNumber", entry.version.number)
                }
            }))
            put("issues", JsonArray(resolution.issues.map { issue ->
                buildJsonObject {
                    put("severity", issue.severity.name)
                    put("message", issue.message)
                    put("projectIds", JsonArray(issue.projectIds.map(::JsonPrimitive)))
                }
            }))
        }
    }

    private suspend fun installResolvedResources(args: JsonObject): DaemonResourceTask {
        val items = args.objects("items").map { item ->
            val provider = item.string("providerId").orEmpty().trim().lowercase()
                .ifEmpty { ResourceCenterV2Client.PROVIDER_MODRINTH }
            require(provider == ResourceCenterV2Client.PROVIDER_MODRINTH || provider == ResourceCenterV2Client.PROVIDER_CURSEFORGE) {
                "不支持的资源来源：$provider"
            }
            val type = item.requiredString("type")
            require(type in setOf("mod", "plugin", "modpack", "datapack")) { "不支持的资源类型：$type" }
            DaemonResourceInstallItem(
                projectId = item.requiredString("projectId"),
                versionId = item.requiredString("versionId"),
                type = type,
                provider = provider,
            )
        }
        require(items.isNotEmpty()) { "安装清单为空" }
        return client.installResources(
            args.id,
            args.requiredString("gameVersion").trim(),
            args.string("loader").orEmpty().trim(),
            items,
        )
    }

    private suspend fun startConsole(id: Long) = streams.withLock {
        consoleJob?.cancelAndJoin()
        val owner = consoleLock.withLock {
            consoleOwner?.workspace?.close()
            ConsoleOwner(id, ++consoleEpoch).also {
                consoleOwner = it
                consoleState = ConsoleBuffer()
            }
        }
        consoleJob = scope.launch {
            console.run(id) { event ->
                consoleLock.withLock eventLock@{
                    if (consoleOwner !== owner) return@eventLock
                    when (event) {
                        ConsoleEvent.Connected -> {
                            consoleState.connected = true
                            consoleState.error = null
                        }
                        ConsoleEvent.Disconnected -> consoleState.connected = false
                        is ConsoleEvent.AuthenticationFailed -> {
                            consoleState.connected = false
                            consoleState.error = if (event.httpStatus == 401) "控制台鉴权失败，请检查 API Key。" else "没有控制台访问权限。"
                        }
                        ConsoleEvent.OutputTooLarge -> {
                            consoleState.connected = false
                            consoleState.error = "控制台日志过大，无法继续接收。"
                        }
                        ConsoleEvent.EulaRequired -> consoleState.eulaRequired = true
                        ConsoleEvent.Gap -> {
                            if (owner.workspace.markGap()) owner.panel = owner.workspace.snapshot()
                            consoleState.append("［控制台日志可能有缺失］")
                        }
                        is ConsoleEvent.Log -> {
                            val line = redact(event.line)
                            try {
                                if (owner.workspace.updateLog(line)) owner.panel = owner.workspace.snapshot()
                            } catch (error: ConsolePluginException) {
                                owner.workspace.markGap()
                                owner.panel = owner.workspace.snapshot()
                                consoleState.error = "Rolithax Schema: ${error.message}"
                            }
                            consoleState.append(line)
                        }
                        is ConsoleEvent.CommandResult -> event.message?.let { consoleState.append(redact(it)) }
                    }
                }
            }
        }
        owner.epoch
    }

    private suspend fun stopConsole() = streams.withLock {
        consoleJob?.cancelAndJoin()
        consoleJob = null
        consoleLock.withLock {
            consoleOwner?.workspace?.close()
            consoleOwner = null
            consoleState = ConsoleBuffer()
        }
    }

    private suspend fun pollConsole(args: JsonObject): JsonObject {
        val (delta, panel) = consoleLock.withLock {
            val owner = consoleOwner
            if (args.number("streamEpoch") != null) requireConsoleOwner(args)
            val after = args.number("afterSequence")?.coerceAtLeast(0) ?: 0
            val limit = args.number("limit")?.coerceIn(1, 1000)?.toInt() ?: 1000
            val panel = args.number("afterPanelRevision")?.let { revision ->
                owner?.panel?.takeIf { it.revision != revision }
            }
            consoleState.delta(after, limit, owner?.epoch ?: 0) to panel
        }
        return delta.payload(panel)
    }

    private suspend fun sendConsoleCommand(args: JsonObject) = streams.withLock {
        if (args.number("streamEpoch") != null) consoleLock.withLock { requireConsoleOwner(args) }
        console.sendCommand(args.requiredString("command"))
    }

    private fun inspectConsolePlugin(args: JsonObject): JsonElement =
        Json.encodeToJsonElement(ConsolePluginCompiler.compile(args.pluginSource()).commands)

    private suspend fun changeConsolePlugin(args: JsonObject, restore: Boolean): JsonElement = streams.withLock {
        consoleLock.withLock {
            val owner = requireConsoleOwner(args)
            val snapshot = if (restore) owner.workspace.restoreBuiltIn()
            else owner.workspace.reload(args.pluginSource(), args.strings("allowedCommands").toSet())
            owner.panel = snapshot
            if (consoleState.error?.startsWith("Rolithax Schema:") == true) consoleState.error = null
            Json.encodeToJsonElement(snapshot)
        }
    }

    private suspend fun prepareConsolePanelAction(args: JsonObject): String = consoleLock.withLock {
        consolePanelCommand(args)
    }

    private suspend fun sendConsolePanelAction(args: JsonObject) = streams.withLock {
        val command = consoleLock.withLock {
            consolePanelCommand(args).also {
                require(it == args.requiredString("confirmedCommand")) { "面板命令已更新，请重新确认" }
            }
        }
        console.sendCommand(command)
    }

    private fun consolePanelCommand(args: JsonObject): String {
        val owner = requireConsoleOwner(args)
        if (!consoleState.connected) throw DaemonException("控制台尚未连接")
        val arguments: Map<String, String> = args["arguments"]?.let { Json.decodeFromJsonElement(it) } ?: emptyMap()
        val revision = requireNotNull(args.number("packageRevision")) { "缺少面板版本" }
        return owner.workspace.command(args.requiredString("actionId"), arguments, revision)
            ?: throw DaemonException("面板命令不可用，请检查插件权限及输入")
    }

    private fun requireConsoleOwner(args: JsonObject): ConsoleOwner {
        val owner = consoleOwner
        if (owner == null || owner.id != args.id || owner.epoch != args.number("streamEpoch"))
            throw DaemonException("控制台实例已切换")
        return owner
    }

    private suspend fun startMonitor() = streams.withLock {
        if (monitorJob?.isActive == true) return@withLock
        monitorJob = scope.launch {
            monitor.run { event ->
                monitorState.value = when (event) {
                    SystemMonitorEvent.Connected -> MonitorSnapshot(connected = true)
                    SystemMonitorEvent.Disconnected -> MonitorSnapshot()
                    is SystemMonitorEvent.Stats -> MonitorSnapshot(connected = true, stats = event)
                }
            }
        }
    }

    private suspend fun stopMonitor() = streams.withLock {
        monitorJob?.cancelAndJoin()
        monitorJob = null
        monitorState.value = MonitorSnapshot()
    }

    private suspend fun startCreation(id: String) = streams.withLock {
        creationJob?.cancelAndJoin()
        creationState.value = JsonObject(emptyMap())
        creationJob = scope.launch {
            creation.run(id) { event ->
                creationState.value = buildJsonObject {
                    put("connected", event != CreationProgressEvent.Disconnected)
                    if (event is CreationProgressEvent.Update) {
                        put("serverId", event.serverId)
                        put("message", redact(event.message))
                        put("progress", event.progress)
                    }
                }
            }
        }
    }

    private suspend fun stopCreation() = streams.withLock {
        creationJob?.cancelAndJoin()
        creationJob = null
        creationState.value = JsonObject(emptyMap())
    }
}

private class ConsoleOwner(val id: Long, val epoch: Long) {
    val workspace = ConsolePluginWorkspace()
    var panel = workspace.snapshot()
}

private class ConsoleBuffer {
    var connected = false
    var error: String? = null
    var eulaRequired = false
    private var sequence = 0L
    private val lines = ArrayDeque<Pair<Long, String>>()

    fun append(line: String) {
        if (lines.size == 1000) lines.removeFirst()
        lines.addLast(++sequence to line.take(8_192))
    }

    fun delta(after: Long, limit: Int, epoch: Long) = ConsoleDelta(
        connected, error, eulaRequired, epoch, lines.firstOrNull()?.first ?: sequence + 1,
        lines.asSequence().filter { it.first > after }.take(limit).toList(),
    )
}

private data class ConsoleDelta(
    val connected: Boolean,
    val error: String?,
    val eulaRequired: Boolean,
    val epoch: Long,
    val firstAvailableSequence: Long,
    val lines: List<Pair<Long, String>>,
) {
    fun payload(panel: ConsolePanelSnapshot?) = buildJsonObject {
        put("connected", connected)
        error?.let { put("error", it) }
        put("eulaRequired", eulaRequired)
        put("streamEpoch", epoch)
        put("firstAvailableSequence", firstAvailableSequence)
        panel?.let { put("panel", Json.encodeToJsonElement(it)) }
        put("lines", JsonArray(lines.map { (number, line) ->
            buildJsonObject {
                put("sequence", number)
                put("line", line)
            }
        }))
    }
}

private data class MonitorSnapshot(val connected: Boolean = false, val stats: SystemMonitorEvent.Stats? = null) {
    fun payload() = buildJsonObject {
        put("connected", connected)
        stats?.let {
            put("cpu", it.cpu)
            put("memTotal", it.memTotal)
            put("memUsed", it.memUsed)
            put("memUsage", it.memUsage)
            put("timestamp", it.timestamp)
        }
    }
}

internal fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.requiredString(key: String): String =
    requireNotNull(string(key)?.takeIf { it.isNotBlank() }) { "缺少参数 $key" }

internal fun JsonObject.flag(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
private fun JsonObject.number(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull
private val JsonObject.id: Long get() = requireNotNull(number("id")?.takeIf { it > 0 }) { "实例 ID 无效" }
private fun JsonObject.strings(key: String): List<String> = Json.decodeFromJsonElement(get(key) ?: JsonArray(emptyList()))
private fun JsonObject.pluginSource(): ConsolePluginSource =
    Json.decodeFromJsonElement(get("source") ?: throw IllegalArgumentException("缺少控制台插件内容"))
private fun JsonObject.objects(key: String): List<JsonObject> =
    (get(key) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
private fun JsonObject.stringList(key: String): List<String> =
    (get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.orEmpty()

private fun JsonObject.projectPlaceholder(requireType: Boolean = false): ResourceProject {
    val id = requiredString("projectId")
    val provider = string("providerId").orEmpty().trim().lowercase()
        .ifEmpty { ResourceCenterV2Client.PROVIDER_MODRINTH }
    val type = string("typeHint")?.trim()?.takeIf { it.isNotBlank() }
        ?: string("type")?.trim()?.takeIf { it.isNotBlank() }
        ?: if (requireType) throw IllegalArgumentException("缺少参数 type") else "mod"
    return ResourceProject(
        id = id,
        name = string("title")?.takeIf { it.isNotBlank() }
            ?: string("name")?.takeIf { it.isNotBlank() } ?: id,
        summary = string("summary")?.takeIf { it.isNotBlank() }
            ?: string("description").orEmpty(),
        author = string("author").orEmpty(),
        iconUrl = string("iconUrl")?.takeIf { it.isNotBlank() },
        downloads = number("downloads") ?: 0L,
        updatedAt = string("updatedAt").orEmpty(),
        type = type,
        loaders = stringList("loaders"),
        gameVersions = stringList("gameVersions"),
        serverCompatible = if (containsKey("serverCompatible")) flag("serverCompatible") else true,
        clientCompatible = if (containsKey("clientCompatible")) flag("clientCompatible") else true,
        providerId = provider,
        slug = string("slug")?.takeIf { it.isNotBlank() },
        description = string("description")?.takeIf { it.isNotBlank() },
    )
}

private fun ResourceProject.resourceJson(includeFullDescription: Boolean): JsonObject = buildJsonObject {
    put("mergeKey", mergeKey())
    val descriptionText = if (includeFullDescription) {
        description?.takeIf { it.isNotBlank() } ?: summary
    } else {
        summary
    }
    put("id", id)
    put("title", name)
    put("name", name)
    put("description", descriptionText)
    put("summary", summary)
    put("author", author)
    put("iconUrl", iconUrl ?: "")
    put("downloads", downloads)
    put("updatedAt", updatedAt)
    put("providerId", providerId.orEmpty())
    put("slug", slug.orEmpty())
    put("type", type)
    put("loaders", JsonArray(loaders.map(::JsonPrimitive)))
    put("gameVersions", JsonArray(gameVersions.map(::JsonPrimitive)))
    put("serverCompatible", serverCompatible)
    put("clientCompatible", clientCompatible)
}

private fun validateMemory(settings: JsonObject) {
    fun memory(key: String): Int? {
        val value = settings.string(key)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return requireNotNull(value.toIntOrNull()?.takeIf { it >= 0 }) { "内存必须为非负整数" }
    }
    val min = memory("minM")
    val max = memory("maxM")
    require(min == null || max == null || min <= max) { "最大内存不能小于最小内存" }
}
