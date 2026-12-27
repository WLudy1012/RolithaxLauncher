package com.wludy.rolithax.launcher.desktop

import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceIssue
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceResolution
import com.wludy.rolithax.launcher.shared.ResourceCenterV2Client

internal data class ResourceTarget(val gameVersion: String, val loader: String)

internal val RESOURCE_TYPES: List<String> = listOf("mod", "plugin", "modpack", "datapack")

private val PLUGIN_SERVER_LOADERS = setOf(
    "paper", "purpur", "spigot", "bukkit", "folia", "velocity", "waterfall", "bungeecord", "sponge",
)

/** 首屏分类跟随实例加载器：插件服默认“插件”，其它默认“模组”；仅影响浏览，可手动切换。 */
internal fun defaultResourceTypeForLoader(loader: String?): String =
    if (loader?.trim()?.lowercase() in PLUGIN_SERVER_LOADERS) "plugin" else "mod"

private val MINECRAFT_VERSION = Regex("""(?<!\d)(1\.\d+(?:\.\d+)?|26\.\d+(?:\.\d+)?)""")
private val RESOURCE_LOADER_MARKERS = listOf(
    "neoforge", "legacy-fabric", "fabric", "quilt", "forge",
    "folia", "purpur", "paper", "spigot", "bukkit",
    "velocity", "waterfall", "bungeecord", "sponge", "vanilla",
)

/**
 * 从实例核心字符串解析资源目标：`paper-1.21.1` → 1.21.1/paper，`fabric-1.21.1` → 1.21.1/fabric，
 * `vanilla-1.21.1` → 1.21.1/vanilla。识别不到的部分留空，不把未知值当通配。
 */
internal fun parseResourceTarget(core: String?): ResourceTarget {
    val text = core.orEmpty().trim()
    if (text.isEmpty()) return ResourceTarget("", "")
    val version = MINECRAFT_VERSION.find(text)?.groupValues?.get(1).orEmpty()
    val lower = text.lowercase()
    val loader = RESOURCE_LOADER_MARKERS.firstOrNull(lower::contains).orEmpty()
    return ResourceTarget(version, loader)
}

/** 目标版本必须填写；模组/插件/整合包必须有加载器，纯数据包允许无加载器（与 shared Resolver 一致）。 */
internal fun resourceTargetBlockingIssues(
    gameVersion: String,
    loader: String,
    cart: List<ResourceProject>,
): List<ResourceIssue> {
    val ids = cart.mapTo(linkedSetOf()) { it.id }
    val issues = mutableListOf<ResourceIssue>()
    if (gameVersion.isBlank()) {
        issues += ResourceIssue(
            ResourceIssue.Severity.BLOCKING,
            "请填写目标 Minecraft 版本（例如 1.21.1）后再自动解析。",
            ids,
        )
    }
    val needsLoader = cart.any { it.type.trim().lowercase() in setOf("mod", "plugin", "modpack") }
    if (needsLoader && loader.isBlank()) {
        issues += ResourceIssue(
            ResourceIssue.Severity.BLOCKING,
            "请填写目标加载器（例如 fabric、paper）后再自动解析模组、插件或整合包；纯数据包可留空。",
            ids,
        )
    }
    return issues
}

internal fun blockedResolution(issues: List<ResourceIssue>): ResourceResolution = ResourceResolution(emptyList(), issues)

internal fun normalizeResourceProvider(providerId: String?): String = when (providerId?.trim()?.lowercase()) {
    ResourceCenterV2Client.PROVIDER_MODRINTH -> ResourceCenterV2Client.PROVIDER_MODRINTH
    ResourceCenterV2Client.PROVIDER_CURSEFORGE -> ResourceCenterV2Client.PROVIDER_CURSEFORGE
    ResourceCenterV2Client.PROVIDER_MCIM -> ResourceCenterV2Client.PROVIDER_MCIM
    else -> ResourceCenterV2Client.PROVIDER_ALL
}

/** 具体资源项目的来源，缺失时按 shared 默认归到 Modrinth；`mcim` 只作搜索来源，结果已规范化为 canonical providerId。 */
internal fun resourceProjectProvider(project: ResourceProject): String =
    when (project.providerId?.trim()?.lowercase()) {
        ResourceCenterV2Client.PROVIDER_CURSEFORGE -> ResourceCenterV2Client.PROVIDER_CURSEFORGE
        else -> ResourceCenterV2Client.PROVIDER_MODRINTH
    }

/** 仅单独选择 CurseForge 时限制为模组；MCIM 国内镜像允许 mod/plugin/modpack/datapack（CF 镜像子集仍只出 mod）。 */
internal fun normalizeResourceType(type: String?, providerId: String?): String {
    val normalized = type?.trim()?.lowercase()?.takeIf { it in RESOURCE_TYPES } ?: "mod"
    return if (normalizeResourceProvider(providerId) == ResourceCenterV2Client.PROVIDER_CURSEFORGE) "mod" else normalized
}

internal fun resourceCartKey(providerId: String?, projectId: String): String =
    (providerId?.trim()?.lowercase().orEmpty().ifBlank { ResourceCenterV2Client.PROVIDER_MODRINTH }) + ":" + projectId.trim()

internal fun resourceProjectKey(project: ResourceProject): String =
    resourceCartKey(resourceProjectProvider(project), project.id)

internal fun resourceEntryKey(entry: ResourceCartEntry): String =
    resourceCartKey(entry.providerId, entry.project.id)

private fun normalizedCartProject(project: ResourceProject): ResourceProject {
    val provider = resourceProjectProvider(project)
    return if (project.providerId == provider) project else project.copy(providerId = provider)
}

/** 按 providerId + id 去重；重复加入返回原清单。 */
internal fun addResourceProject(cart: List<ResourceProject>, project: ResourceProject): List<ResourceProject> {
    val normalized = normalizedCartProject(project)
    val key = resourceProjectKey(normalized)
    if (cart.any { resourceProjectKey(it) == key }) return cart
    return cart + normalized
}

internal fun removeResourceProject(cart: List<ResourceProject>, project: ResourceProject): List<ResourceProject> {
    val key = resourceProjectKey(project)
    return cart.filterNot { resourceProjectKey(it) == key }
}

internal fun cartContainsResource(cart: List<ResourceProject>, project: ResourceProject): Boolean =
    cart.any { resourceProjectKey(it) == resourceProjectKey(project) }

/** 清单条目不带版本：占位版本由 shared resolver 在解析时替换。 */
internal fun resourceCartEntries(cart: List<ResourceProject>): List<ResourceCartEntry> =
    cart.map { project ->
        val normalized = normalizedCartProject(project)
        ResourceCartEntry(normalized, ResourceCenterV2Client.autoVersion(), resourceProjectProvider(normalized))
    }

/** 详情响应合并到列表项，并强制保留用户在列表分类（如 plugin）中的类型与来源。 */
internal fun applyResourceDetail(listProject: ResourceProject, detail: ResourceProject): ResourceProject = detail.copy(
    id = listProject.id.ifBlank { detail.id },
    name = detail.name.ifBlank { listProject.name },
    summary = detail.summary.ifBlank { listProject.summary },
    author = detail.author.ifBlank { listProject.author },
    iconUrl = detail.iconUrl ?: listProject.iconUrl,
    downloads = maxOf(detail.downloads, listProject.downloads),
    updatedAt = detail.updatedAt.ifBlank { listProject.updatedAt },
    type = listProject.type.trim().lowercase().ifBlank { detail.type.trim().lowercase() },
    loaders = detail.loaders.ifEmpty { listProject.loaders },
    gameVersions = detail.gameVersions.ifEmpty { listProject.gameVersions },
    providerId = resourceProjectProvider(listProject),
    slug = detail.slug ?: listProject.slug,
    description = detail.description ?: listProject.description,
)

internal fun resolutionAutoAddedEntries(
    cart: List<ResourceProject>,
    resolution: ResourceResolution,
): List<ResourceCartEntry> {
    val roots = cart.mapTo(mutableSetOf()) { resourceProjectKey(it) }
    return resolution.entries.filterNot { resourceEntryKey(it) in roots }
}

/** 旧解析结果是否仍覆盖当前清单（清单/目标变化时 controller 会清空解析结果）。 */
internal fun resolutionCoversCart(resolution: ResourceResolution, cart: List<ResourceProject>): Boolean {
    if (resolution.entries.isEmpty() || cart.isEmpty()) return false
    val resolved = resolution.entries.mapTo(mutableSetOf()) { resourceEntryKey(it) }
    return cart.all { resourceProjectKey(it) in resolved }
}

internal fun resourceResolutionReady(resolution: ResourceResolution?, targetIssues: List<ResourceIssue>): Boolean =
    resolution != null && !resolution.blocked && resolution.entries.isNotEmpty() && targetIssues.isEmpty()

internal fun resourceVersionLabel(entry: ResourceCartEntry): String {
    val name = entry.version.name.trim()
    val number = entry.version.number.trim()
    return when {
        name.isNotEmpty() && number.isNotEmpty() && !name.contains(number, ignoreCase = true) -> "$name · $number"
        name.isNotEmpty() -> name
        number.isNotEmpty() -> number
        else -> entry.version.id
    }
}

private val TERMINAL_RESOURCE_TASK_STATUS = setOf("completed", "success", "succeeded", "failed", "error", "cancelled", "canceled")

internal fun resourceTaskActive(status: String?): Boolean {
    val normalized = status?.trim()?.lowercase().orEmpty()
    return normalized.isNotEmpty() && normalized !in TERMINAL_RESOURCE_TASK_STATUS
}

/** 资源页打开且有非终态安装任务时，阻止离开页面，避免丢失任务状态/取消入口。 */
internal fun resourceTaskBlocksNavigation(resourcePageOpen: Boolean, status: String?): Boolean =
    resourcePageOpen && resourceTaskActive(status)

internal fun resourceTaskStatusLabel(status: String?): String = when (status?.trim()?.lowercase()) {
    "queued", "pending" -> "排队中"
    "running", "installing", "in_progress" -> "安装中"
    "completed", "success", "succeeded" -> "已完成"
    "failed", "error" -> "失败"
    "cancelled", "canceled" -> "已取消"
    else -> status?.trim().orEmpty().ifBlank { "未知" }
}

internal fun resourceProviderLabel(providerId: String?): String = when (providerId?.trim()?.lowercase()) {
    ResourceCenterV2Client.PROVIDER_MODRINTH -> "Modrinth"
    ResourceCenterV2Client.PROVIDER_CURSEFORGE -> "CurseForge"
    ResourceCenterV2Client.PROVIDER_MCIM -> "MCIM 国内镜像"
    ResourceCenterV2Client.PROVIDER_ALL -> "全部来源"
    else -> "Modrinth"
}

/** 来源选项说明：明确 MCIM 国内镜像是独立来源；“全部来源”仍只聚合 Modrinth 与 CurseForge。 */
internal fun resourceProviderDescription(providerId: String?): String = when (normalizeResourceProvider(providerId)) {
    ResourceCenterV2Client.PROVIDER_MCIM ->
        "MCIM 国内镜像：搜索只走国内镜像接口（Modrinth v2 镜像支持模组/插件/整合包/数据包；" +
            "CurseForge v1 镜像仅模组，复用 MSLAPI 公共令牌），不回退官方搜索；" +
            "结果按 Modrinth / CurseForge 归源，详情、解析与安装复用原链路。"
    ResourceCenterV2Client.PROVIDER_MODRINTH ->
        "Modrinth：官方 v3 优先，失败时回退 MCIM v2 镜像。"
    ResourceCenterV2Client.PROVIDER_CURSEFORGE ->
        "CurseForge：MCIM 镜像优先，失败时回退官方 API；仅支持模组。"
    else ->
        "全部来源：聚合 Modrinth 与 CurseForge 的搜索结果；MCIM 国内镜像是独立来源，" +
            "需要搜索只走国内镜像接口时请单独选择“MCIM 国内镜像”。"
}

internal fun resourceTypeLabel(type: String?): String = when (type?.trim()?.lowercase()) {
    "mod" -> "模组"
    "plugin" -> "插件"
    "modpack" -> "整合包"
    "datapack" -> "数据包"
    else -> type?.trim().orEmpty().ifBlank { "资源" }
}

/** 中文错误前缀 + 有界的异常细节；避免异常里的换行或超长内容破坏提示。 */
internal fun resourceErrorMessage(prefix: String, error: Throwable?): String {
    val raw = error?.message?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
    if (raw.isEmpty()) return prefix
    val detail = if (raw.length > 160) raw.take(160) + "…" else raw
    return "$prefix（$detail）"
}

private val DESCRIPTION_SCRIPT_STYLE = Regex("""(?is)<(script|style)\b[^>]*>.*?</\1\s*>""")
private val DESCRIPTION_COMMENT = Regex("""(?s)<!--.*?-->""")
private val DESCRIPTION_BR = Regex("""(?i)<\s*br\s*/?\s*>""")
private val DESCRIPTION_LIST_ITEM = Regex("""(?i)<\s*li(?:\s[^>]*)?>""")
private val DESCRIPTION_BLOCK_END = Regex("""(?i)<\s*/\s*(?:p|div|section|article|h[1-6]|ul|ol|tr|table|blockquote|pre)\s*>""")
private val DESCRIPTION_BLOCK_START = Regex("""(?i)<\s*(?:p|div|section|article|h[1-6]|ul|ol|tr|table|blockquote|pre)(?:\s[^>]*)?>""")
private val DESCRIPTION_TAG = Regex("""(?s)<\s*/?\s*[a-zA-Z][^>]*>""")
private val DESCRIPTION_ENTITY = Regex("""&(?:#x([0-9a-fA-F]+)|#(\d+)|([a-zA-Z]+));""")
private val DESCRIPTION_HEADING = Regex("""^\s{0,3}#{1,6}\s+""")
private val DESCRIPTION_RULE = Regex("""^\s{0,3}([-*_])(?:\s*\1){2,}\s*$""")
private val DESCRIPTION_QUOTE = Regex("""^\s{0,3}>\s?""")
private val DESCRIPTION_BULLET = Regex("""^\s{0,3}[-*+]\s+""")
private val DESCRIPTION_IMAGE = Regex("""!\[([^\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)""")
private val DESCRIPTION_LINK = Regex("""\[([^\]]+)\]\(([^)\s]+)(?:\s+"[^"]*")?\)""")
private val DESCRIPTION_INLINE_CODE = Regex("""`([^`\n]+)`""")
private val DESCRIPTION_BOLD_STAR = Regex("""\*\*([^\n]+?)\*\*""")
private val DESCRIPTION_BOLD_UNDERSCORE = Regex("""(?<!\w)__([^\n]+?)__(?!\w)""")
private val DESCRIPTION_ITALIC_STAR = Regex("""(?<![*\w])\*(?!\s)([^*\n]+?)(?<!\s)\*(?![*\w])""")
private val DESCRIPTION_ITALIC_UNDERSCORE = Regex("""(?<![_\w])_(?!\s)([^_\n]+?)(?<!\s)_(?![_\w])""")

private fun decodeDescriptionEntity(match: MatchResult): String {
    val hex = match.groupValues[1]
    val decimal = match.groupValues[2]
    val named = match.groupValues[3]
    val codePoint = when {
        hex.isNotEmpty() -> hex.toIntOrNull(16)
        decimal.isNotEmpty() -> decimal.toIntOrNull()
        else -> when (named.lowercase()) {
            "amp" -> '&'.code
            "lt" -> '<'.code
            "gt" -> '>'.code
            "quot" -> '"'.code
            "apos" -> '\''.code
            "nbsp" -> ' '.code
            "mdash" -> 0x2014
            "ndash" -> 0x2013
            "hellip" -> 0x2026
            else -> return match.value
        }
    } ?: return match.value
    if (codePoint <= 0 || codePoint > 0x10FFFF || codePoint in 0xD800..0xDFFF) return match.value
    return String(Character.toChars(codePoint))
}

/**
 * 把 HTML / Markdown 资源介绍清理成可读纯文本：去掉标签、脚本与标记符号，保留段落/列表/链接文字。
 * 仅做展示清理，不修改 state 中保存的原文。
 */
internal fun resourceDescriptionText(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    var text = raw.replace("\r\n", "\n").replace('\r', '\n')
    text = DESCRIPTION_SCRIPT_STYLE.replace(text, "")
    text = DESCRIPTION_COMMENT.replace(text, "")
    text = DESCRIPTION_BR.replace(text, "\n")
    text = DESCRIPTION_LIST_ITEM.replace(text, "\n• ")
    text = DESCRIPTION_BLOCK_END.replace(text, "\n")
    text = DESCRIPTION_BLOCK_START.replace(text, "\n")
    text = DESCRIPTION_TAG.replace(text, "")
    text = DESCRIPTION_ENTITY.replace(text, ::decodeDescriptionEntity)

    val lines = text.split('\n')
    val cleaned = ArrayList<String>(lines.size)
    var inFence = false
    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            inFence = !inFence
            continue
        }
        if (inFence) {
            cleaned += line.trimEnd()
            continue
        }
        if (trimmed.isEmpty()) {
            cleaned += ""
            continue
        }
        if (DESCRIPTION_RULE.matches(line)) {
            cleaned += ""
            continue
        }
        var value = DESCRIPTION_HEADING.replace(line, "")
        value = DESCRIPTION_QUOTE.replace(value, "")
        value = DESCRIPTION_BULLET.replace(value, "• ")
        cleaned += value
    }
    text = cleaned.joinToString("\n")

    text = DESCRIPTION_IMAGE.replace(text) { match ->
        val alt = match.groupValues[1].trim()
        if (alt.isEmpty()) "（图片）" else "$alt（图片）"
    }
    text = DESCRIPTION_LINK.replace(text) { match ->
        val label = match.groupValues[1].trim()
        val url = match.groupValues[2].trim()
        if (label.isEmpty() || label == url) url else "$label（$url）"
    }
    text = DESCRIPTION_INLINE_CODE.replace(text, "$1")
    text = DESCRIPTION_BOLD_STAR.replace(text, "$1")
    text = DESCRIPTION_BOLD_UNDERSCORE.replace(text, "$1")
    text = DESCRIPTION_ITALIC_STAR.replace(text, "$1")
    text = DESCRIPTION_ITALIC_UNDERSCORE.replace(text, "$1")

    val output = StringBuilder(text.length)
    var pendingBlank = false
    for (rawLine in text.split('\n')) {
        val line = rawLine.trimEnd()
        if (line.isEmpty()) {
            pendingBlank = output.isNotEmpty()
            continue
        }
        if (output.isNotEmpty()) {
            output.append('\n')
            if (pendingBlank) output.append('\n')
        }
        output.append(line)
        pendingBlank = false
    }
    return output.toString().trim()
}
