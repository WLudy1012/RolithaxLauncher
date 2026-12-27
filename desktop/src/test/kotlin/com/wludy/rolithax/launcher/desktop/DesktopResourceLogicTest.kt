package com.wludy.rolithax.launcher.desktop

import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceIssue
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceResolution
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import com.wludy.rolithax.launcher.shared.ResourceCenterV2Client
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DesktopResourceLogicTest {
    private fun project(
        id: String,
        name: String = id,
        type: String = "mod",
        providerId: String? = "modrinth",
        description: String? = null,
    ) = ResourceProject(
        id = id,
        name = name,
        summary = "summary-$id",
        author = "author-$id",
        iconUrl = null,
        downloads = 100,
        updatedAt = "2026-01-01T00:00:00Z",
        type = type,
        loaders = listOf("fabric"),
        gameVersions = listOf("1.21.1"),
        serverCompatible = true,
        providerId = providerId,
        slug = id,
        description = description,
    )

    private fun version(
        id: String,
        name: String = id,
        number: String = id,
    ) = ResourceVersion(
        id = id,
        name = name,
        number = number,
        gameVersions = listOf("1.21.1"),
        loaders = listOf("fabric"),
        files = emptyList(),
        dependencies = emptyList(),
        serverCompatible = true,
    )

    private fun entry(
        project: ResourceProject,
        versionId: String,
        providerId: String = project.providerId ?: ResourceCenterV2Client.PROVIDER_MODRINTH,
    ) = ResourceCartEntry(project, version(versionId), providerId)

    @Test
    fun parsesTargetVersionAndLoaderFromInstanceCore() {
        assertEquals(ResourceTarget("1.21.1", "paper"), parseResourceTarget("paper-1.21.1"))
        assertEquals(ResourceTarget("1.21.1", "fabric"), parseResourceTarget("fabric-1.21.1"))
        assertEquals(ResourceTarget("1.21.1", "vanilla"), parseResourceTarget("vanilla-1.21.1"))
        assertEquals(ResourceTarget("1.20.1", "neoforge"), parseResourceTarget("neoforge-1.20.1-47.2.0"))
        assertEquals(ResourceTarget("1.21.1", "legacy-fabric"), parseResourceTarget("legacy-fabric-1.21.1"))
        assertEquals(ResourceTarget("1.21.1", "paper"), parseResourceTarget("paper-server-mc.1.21.1-loader.0.16.0"))
        assertEquals(ResourceTarget("", ""), parseResourceTarget("unknown-core.jar"))
        assertEquals(ResourceTarget("1.20.1", ""), parseResourceTarget("custom-build-1.20.1"))
        assertEquals(ResourceTarget("", ""), parseResourceTarget(null))
        assertEquals(ResourceTarget("", ""), parseResourceTarget("   "))
    }

    @Test
    fun cartAddsDeduplicateByProviderAndIdAndRemovalsMatchKey() {
        val sodium = project("sodium", providerId = "modrinth")
        val sodiumRenamed = project("sodium", name = "Sodium 2", providerId = "MODRINTH")
        val forgeProject = project("238222", name = "JEI", providerId = "curseforge")
        val noProvider = project("lithium", providerId = null)

        var cart: List<ResourceProject> = emptyList()
        cart = addResourceProject(cart, sodium)
        val afterDuplicate = addResourceProject(cart, sodiumRenamed)
        assertSame(cart, afterDuplicate)
        assertEquals(1, cart.size)
        assertEquals("modrinth", cart.single().providerId)

        cart = addResourceProject(cart, forgeProject)
        assertEquals(2, cart.size)
        cart = addResourceProject(cart, noProvider)
        assertEquals(3, cart.size)
        assertEquals("modrinth", cart.last().providerId)
        cart = addResourceProject(cart, project("lithium", providerId = "modrinth"))
        assertEquals(3, cart.size)

        assertTrue(cartContainsResource(cart, project("sodium", providerId = "modrinth", name = "anything")))
        assertFalse(cartContainsResource(cart, project("sodium", providerId = "curseforge")))
        cart = removeResourceProject(cart, forgeProject)
        assertEquals(2, cart.size)
        assertFalse(cartContainsResource(cart, forgeProject))
        assertFalse(cartContainsResource(removeResourceProject(cart, project("missing")), project("missing")))
        assertEquals(2, removeResourceProject(cart, project("missing")).size)
    }

    @Test
    fun cartEntriesUseAutoPlaceholderVersionAndNormalizedProvider() {
        val cart = listOf(project("a"), project("42", providerId = "curseforge"), project("b", providerId = null))
        val entries = resourceCartEntries(cart)
        assertEquals(3, entries.size)
        assertTrue(entries.all { it.version.id == ResourceCenterV2Client.autoVersion().id })
        assertTrue(entries.all { it.version.id == "__auto__" })
        assertEquals(listOf("modrinth", "curseforge", "modrinth"), entries.map { it.providerId })
        assertEquals(listOf("modrinth", "curseforge", "modrinth"), entries.map { it.project.providerId })
        assertEquals("a", entries.first().project.id)
    }

    @Test
    fun targetGuardBlocksMissingVersionOrLoaderBeforeResolution() {
        val mod = project("a", type = "mod")
        val datapack = project("d", type = "datapack")

        val bothMissing = resourceTargetBlockingIssues("", "", listOf(mod))
        assertEquals(2, bothMissing.size)
        assertTrue(bothMissing.all { it.severity == ResourceIssue.Severity.BLOCKING })
        assertTrue(bothMissing.all { it.projectIds == setOf("a") })
        assertTrue(bothMissing.all { it.message.contains("请填写") })

        assertEquals(1, resourceTargetBlockingIssues("1.21.1", "", listOf(mod)).size)
        assertEquals(1, resourceTargetBlockingIssues("", "fabric", listOf(mod)).size)
        assertTrue(resourceTargetBlockingIssues("1.21.1", "fabric", listOf(mod)).isEmpty())
        // 纯数据包不需要加载器；混入模组/插件/整合包时仍必须有加载器。
        assertTrue(resourceTargetBlockingIssues("1.21.1", "", listOf(datapack)).isEmpty())
        assertTrue(resourceTargetBlockingIssues("", "", listOf(datapack)).any { it.message.contains("Minecraft 版本") })
        assertEquals(1, resourceTargetBlockingIssues("1.21.1", "", listOf(datapack, mod)).size)
        assertTrue(resourceTargetBlockingIssues("1.21.1", "vanilla", listOf(datapack)).isEmpty())

        val blocked = blockedResolution(bothMissing)
        assertTrue(blocked.blocked)
        assertTrue(blocked.entries.isEmpty())
        assertEquals(2, blocked.issues.size)
    }

    @Test
    fun autoAddedEntriesExcludeRootsAndKeepBothProviders() {
        val sodium = project("sodium", providerId = "modrinth")
        val fabricApi = project("fabric-api", providerId = "modrinth")
        val jei = project("238222", providerId = "curseforge")
        val cfDependency = project("238223", providerId = "curseforge")
        val resolution = ResourceResolution(
            entries = listOf(
                entry(sodium, "v-sodium"),
                entry(fabricApi, "v-api"),
                entry(jei, "v-jei"),
                entry(cfDependency, "v-cf-dep"),
            ),
            issues = emptyList(),
        )

        val autoAdded = resolutionAutoAddedEntries(listOf(sodium, jei), resolution)
        assertEquals(listOf("fabric-api", "238223"), autoAdded.map { it.project.id })
        assertEquals(listOf("modrinth", "curseforge"), autoAdded.map { it.providerId })

        assertTrue(resolutionCoversCart(resolution, listOf(sodium, fabricApi, jei, cfDependency)))
        assertFalse(resolutionCoversCart(resolution, listOf(sodium, project("extra"))))
        assertFalse(resolutionCoversCart(ResourceResolution(emptyList(), emptyList()), listOf(sodium)))
        assertFalse(resolutionCoversCart(resolution, emptyList()))
    }

    @Test
    fun resolutionReadyRequiresNonBlockedEntriesAndValidTarget() {
        val sodium = project("sodium")
        val valid = ResourceResolution(listOf(entry(sodium, "v1")), listOf(ResourceIssue(ResourceIssue.Severity.INFO, "ok")))
        val blocked = ResourceResolution(emptyList(), listOf(ResourceIssue(ResourceIssue.Severity.BLOCKING, "blocked")))
        val targetIssue = listOf(ResourceIssue(ResourceIssue.Severity.BLOCKING, "target"))

        assertTrue(resourceResolutionReady(valid, emptyList()))
        assertFalse(resourceResolutionReady(valid, targetIssue))
        assertFalse(resourceResolutionReady(blocked, emptyList()))
        assertFalse(resourceResolutionReady(ResourceResolution(emptyList(), emptyList()), emptyList()))
        assertFalse(resourceResolutionReady(null, emptyList()))
    }

    @Test
    fun detailMergeKeepsListTypeAndMergesFullDescription() {
        val listItem = project("luckperms", name = "LuckPerms", type = "plugin", providerId = null)
        val longDescription = "完整介绍".repeat(12_000)
        val detail = listItem.copy(
            name = "LuckPerms 5.4",
            summary = "管理权限",
            author = "Luck",
            type = "mod",
            loaders = listOf("paper"),
            gameVersions = listOf("1.21.1"),
            downloads = 999,
            providerId = "modrinth",
            description = longDescription,
            slug = "luckperms",
        )

        val merged = applyResourceDetail(listItem, detail)
        assertEquals("plugin", merged.type)
        assertEquals("modrinth", merged.providerId)
        assertEquals("LuckPerms 5.4", merged.name)
        assertEquals("管理权限", merged.summary)
        assertEquals("Luck", merged.author)
        assertEquals(999, merged.downloads)
        assertEquals(listOf("paper"), merged.loaders)
        assertEquals(longDescription, merged.description)

        val sparse = ResourceProject(
            id = "luckperms",
            name = "",
            summary = "",
            author = "",
            iconUrl = null,
            downloads = 0,
            updatedAt = "",
            type = "",
            loaders = emptyList(),
            gameVersions = emptyList(),
            serverCompatible = true,
        )
        val fallback = applyResourceDetail(listItem, sparse)
        assertEquals("plugin", fallback.type)
        assertEquals("LuckPerms", fallback.name)
        assertEquals("summary-luckperms", fallback.summary)
        assertEquals("author-luckperms", fallback.author)
        assertEquals(100, fallback.downloads)
    }

    @Test
    fun htmlDescriptionIsCleanedIntoReadableText() {
        val raw = """
            <h1>资源标题</h1>
            <p>Hello <strong>world</strong> &amp; friends</p>
            <script>alert('x')</script>
            <ul><li>One</li><li>Two&nbsp;items</li></ul>
            <p>Line1<br>Line2</p>
            <style>.x{color:red}</style>
        """.trimIndent()

        val text = resourceDescriptionText(raw)
        assertTrue(text.contains("资源标题"))
        assertTrue(text.contains("Hello world & friends"))
        assertTrue(text.contains("• One"))
        assertTrue(text.contains("• Two items"))
        assertTrue(text.contains("Line1\nLine2"))
        assertFalse(text.contains("alert"))
        assertFalse(text.contains("color:red"))
        assertFalse(text.contains("<"))
        assertFalse(text.contains(">"))
        assertFalse(text.contains("&amp;"))
        assertEquals("", resourceDescriptionText(null))
        assertEquals("", resourceDescriptionText("   \n  "))
    }

    @Test
    fun markdownDescriptionAndEntitiesAreCleaned() {
        val raw = listOf(
            "# 标题",
            "",
            "**加粗** 和 [链接](https://example.com) 与 `code`",
            "",
            "- 项目一",
            "- 项目二",
            "",
            "```kotlin",
            "fun main() {}",
            "```",
            "",
            "> 引用",
            "",
            "![图片说明](https://img.example/a.png)",
        ).joinToString("\n")

        val text = resourceDescriptionText(raw)
        assertTrue(text.contains("标题"))
        assertTrue(text.contains("加粗 和 链接（https://example.com） 与 code"))
        assertTrue(text.contains("• 项目一"))
        assertTrue(text.contains("• 项目二"))
        assertTrue(text.contains("fun main() {}"))
        assertTrue(text.contains("引用"))
        assertTrue(text.contains("图片说明（图片）"))
        assertFalse(text.contains("# "))
        assertFalse(text.contains("**"))
        assertFalse(text.contains("```"))
        assertFalse(text.contains("[链接]"))

        val entities = resourceDescriptionText("<p>&#x4F60;&#22909; &mdash; &#20320;</p>")
        assertEquals("你好 — 你", entities)
    }

    @Test
    fun taskStatusHelpersRecognizeTerminalStatesAndLabels() {
        assertTrue(resourceTaskActive("running"))
        assertTrue(resourceTaskActive("QUEUED"))
        assertTrue(resourceTaskActive("installing"))
        assertFalse(resourceTaskActive("completed"))
        assertFalse(resourceTaskActive("success"))
        assertFalse(resourceTaskActive("failed"))
        assertFalse(resourceTaskActive("error"))
        assertFalse(resourceTaskActive("cancelled"))
        assertFalse(resourceTaskActive("canceled"))
        assertFalse(resourceTaskActive(null))
        assertFalse(resourceTaskActive(""))
        assertTrue(resourceTaskBlocksNavigation(resourcePageOpen = true, status = "running"))
        assertFalse(resourceTaskBlocksNavigation(resourcePageOpen = false, status = "running"))
        assertFalse(resourceTaskBlocksNavigation(resourcePageOpen = true, status = "completed"))

        assertEquals("安装中", resourceTaskStatusLabel("running"))
        assertEquals("已完成", resourceTaskStatusLabel("completed"))
        assertEquals("失败", resourceTaskStatusLabel("failed"))
        assertEquals("已取消", resourceTaskStatusLabel("cancelled"))
        assertEquals("排队中", resourceTaskStatusLabel("queued"))
        assertEquals("custom", resourceTaskStatusLabel("custom"))
        assertEquals("未知", resourceTaskStatusLabel(null))
    }

    @Test
    fun defaultResourceTypeFollowsPluginServerLoader() {
        assertEquals("plugin", defaultResourceTypeForLoader("paper"))
        assertEquals("plugin", defaultResourceTypeForLoader("Velocity"))
        assertEquals("plugin", defaultResourceTypeForLoader("folia"))
        assertEquals("mod", defaultResourceTypeForLoader("fabric"))
        assertEquals("mod", defaultResourceTypeForLoader("neoforge"))
        assertEquals("mod", defaultResourceTypeForLoader(""))
    }

    @Test
    fun providerAndTypeNormalizationMatchesSharedClientContract() {
        assertEquals("all", normalizeResourceProvider(null))
        assertEquals("all", normalizeResourceProvider("bogus"))
        assertEquals("curseforge", normalizeResourceProvider(" CurseForge "))
        assertEquals("modrinth", normalizeResourceProvider("MODRINTH"))
        assertEquals("mcim", normalizeResourceProvider("mcim"))
        assertEquals("mcim", normalizeResourceProvider(" MCIM "))

        assertEquals("mod", normalizeResourceType("plugin", "curseforge"))
        assertEquals("datapack", normalizeResourceType("DATAPACK", "all"))
        assertEquals("plugin", normalizeResourceType("plugin", "modrinth"))
        assertEquals("mod", normalizeResourceType("bogus", "modrinth"))
        // MCIM 国内镜像不是 CurseForge mod-only：4 种类型都允许，CF 镜像子集仍只出 mod。
        assertEquals("plugin", normalizeResourceType("plugin", "mcim"))
        assertEquals("modpack", normalizeResourceType("MODPACK", "mcim"))
        assertEquals("datapack", normalizeResourceType("datapack", "mcim"))
        assertEquals("mod", normalizeResourceType("mod", "mcim"))

        assertEquals("Modrinth", resourceProviderLabel(null))
        assertEquals("Modrinth", resourceProviderLabel("modrinth"))
        assertEquals("CurseForge", resourceProviderLabel("curseforge"))
        assertEquals("MCIM 国内镜像", resourceProviderLabel("mcim"))
        assertEquals("MCIM 国内镜像", resourceProviderLabel(" MCIM "))
        assertEquals("全部来源", resourceProviderLabel("all"))
        assertEquals("模组", resourceTypeLabel("mod"))
        assertEquals("插件", resourceTypeLabel("plugin"))
        assertEquals("整合包", resourceTypeLabel("modpack"))
        assertEquals("数据包", resourceTypeLabel("datapack"))
        assertEquals("资源", resourceTypeLabel(null))
    }

    @Test
    fun providerDescriptionsMakeMcimAnIndependentDomesticSource() {
        val mcim = resourceProviderDescription("mcim")
        assertTrue(mcim.contains("MCIM 国内镜像"), mcim)
        assertTrue(mcim.contains("搜索只走国内镜像接口"), mcim)
        assertTrue(mcim.contains("Modrinth v2 镜像"), mcim)
        assertTrue(mcim.contains("CurseForge v1 镜像仅模组"), mcim)
        assertTrue(mcim.contains("不回退官方搜索"), mcim)
        assertTrue(mcim.contains("按 Modrinth / CurseForge 归源"), mcim)

        val all = resourceProviderDescription("all")
        assertTrue(all.contains("聚合 Modrinth 与 CurseForge"), all)
        assertTrue(all.contains("MCIM 国内镜像是独立来源"), all)
        assertEquals(all, resourceProviderDescription("bogus"), "未知来源归一化为 all，说明应与 all 一致")

        assertTrue(resourceProviderDescription("modrinth").contains("官方 v3 优先"), resourceProviderDescription("modrinth"))
        assertTrue(resourceProviderDescription("curseforge").contains("仅支持模组"), resourceProviderDescription("curseforge"))
    }

    @Test
    fun mcimSearchResultsKeepCanonicalProjectProviderInCart() {
        val mirrorResult = project("M1", name = "Mirror Mod", providerId = "modrinth")
        val canonicalResult = project("M1", name = "Mirror Mod", providerId = "MODRINTH")
        val cart = addResourceProject(emptyList(), mirrorResult)
        assertSame(cart, addResourceProject(cart, canonicalResult), "mcim 规范化后的项目应与 canonical 来源条目去重")
        assertEquals("modrinth", cart.single().providerId)
        assertEquals("modrinth", resourceProjectProvider(mirrorResult))

        val cfResult = project("31", name = "Example mod", providerId = "curseforge")
        val withCf = addResourceProject(cart, cfResult)
        assertEquals(listOf("modrinth", "curseforge"), withCf.map { resourceProjectProvider(it) })
        assertEquals("curseforge", resourceCartEntries(withCf).last().providerId)
    }

    @Test
    fun errorMessagesStayChineseBoundedAndSingleLine() {
        val prefix = "资源搜索失败，请检查网络后重试。"
        assertEquals(prefix, resourceErrorMessage(prefix, null))
        assertEquals(prefix, resourceErrorMessage(prefix, IllegalStateException("   ")))

        val message = resourceErrorMessage(prefix, RuntimeException("连接\n超时  了"))
        assertTrue(message.startsWith(prefix))
        assertTrue(message.contains("连接 超时 了"))
        assertFalse(message.contains("\n"))

        val long = resourceErrorMessage(prefix, RuntimeException("x".repeat(500)))
        assertTrue(long.startsWith(prefix))
        assertTrue(long.length < prefix.length + 170)
        assertTrue(long.contains("…"))
    }

    @Test
    fun versionLabelsAvoidDuplicatingNumberAndFallBackToId() {
        val target = project("a")
        assertEquals("Sodium 0.6.0", resourceVersionLabel(ResourceCartEntry(target, version("v1", name = "Sodium 0.6.0", number = "0.6.0"))))
        assertEquals("1.2.3", resourceVersionLabel(ResourceCartEntry(target, version("v1", name = "", number = "1.2.3"))))
        assertEquals("Release A", resourceVersionLabel(ResourceCartEntry(target, version("v1", name = "Release A", number = ""))))
        assertEquals("vid", resourceVersionLabel(ResourceCartEntry(target, version("vid", name = " ", number = ""))))
    }
}
