package com.wludy.rolithax.launcher.ui.servers

import com.wludy.rolithax.launcher.data.resources.ALL_PROVIDERS_ID
import com.wludy.rolithax.launcher.data.resources.CURSEFORGE_PROVIDER_ID
import com.wludy.rolithax.launcher.data.resources.MCIM_PROVIDER_ID

internal val RESOURCE_CATEGORY_IDS = listOf("mod", "plugin", "modpack", "datapack")

/** CurseForge 仅支持模组；MCIM 国内镜像同时覆盖 Modrinth 镜像的四种分类。 */
internal fun providerSupportsCategory(providerId: String, category: String): Boolean =
    if (providerId == CURSEFORGE_PROVIDER_ID) category == "mod" else category in RESOURCE_CATEGORY_IDS

/** 切换来源或分类时修正限制：CurseForge 强制 mod；MCIM 不强制改为 mod，保留当前合法分类。 */
internal fun normalizeCategoryForProvider(providerId: String, category: String): String =
    if (providerSupportsCategory(providerId, category)) category else "mod"

/** “适配服务端”筛选会即时过滤 Modrinth（含 MCIM 的 Modrinth 镜像）；CurseForge 留到解析时按文件标签判断。 */
internal fun providerSupportsServerOnlyFilter(providerId: String): Boolean =
    providerId != CURSEFORGE_PROVIDER_ID

/** CurseForge 按加载器筛选需要指定游戏版本；MCIM 的 Modrinth 镜像支持仅加载器 facets 筛选。 */
internal fun providerRequiresGameVersionForLoader(providerId: String): Boolean =
    providerId == CURSEFORGE_PROVIDER_ID

internal fun resourceProviderDescription(providerId: String, curseForgeKeyConfigured: Boolean): String = when (providerId) {
    ALL_PROVIDERS_ID ->
        "整合 Modrinth 与 CurseForge（各自自动尝试国内镜像回退），按 slug 自动去重；下载优先走国内镜像、失败回退官方源。需要只走国内镜像搜索时，请单独选择 MCIM 国内镜像。"
    "modrinth" -> "Modrinth 官方接口优先，失败时自动回退国内镜像；下载自动尝试国内镜像。"
    CURSEFORGE_PROVIDER_ID -> if (curseForgeKeyConfigured) {
        "已配置个人 API Key（仅发送官方 API）；CurseForge 模组可安装到本机或已更新插件的远端实例。"
    } else {
        "CurseForge 已通过 MSLAPI 公共令牌与国内镜像接入，可直接检索；模组可安装到本机或已更新插件的远端实例。"
    }
    MCIM_PROVIDER_ID ->
        "MCIM 国内镜像：搜索阶段只走国内镜像接口（Modrinth v2 与 CurseForge v1），不请求官方 API、不使用个人 API Key；支持模组、插件、整合包与数据包（CurseForge 仅模组）。详情、版本、清单与安装沿用对应来源链路。"
    else -> "请选择资源来源。"
}
