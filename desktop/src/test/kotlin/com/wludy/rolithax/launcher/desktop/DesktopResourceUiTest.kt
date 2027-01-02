package com.wludy.rolithax.launcher.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceIssue
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceResolution
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import com.wludy.rolithax.launcher.shared.DaemonInstance
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DesktopResourceUiTest {
    @get:Rule val compose = createComposeRule()

    private fun project(
        id: String,
        name: String,
        type: String = "mod",
        providerId: String = "modrinth",
        description: String? = null,
    ) = ResourceProject(
        id = id,
        name = name,
        summary = "摘要-$name",
        author = "作者-$id",
        iconUrl = null,
        downloads = 1200,
        updatedAt = "2026-01-01T00:00:00Z",
        type = type,
        loaders = listOf("fabric"),
        gameVersions = listOf("1.21.1"),
        serverCompatible = true,
        providerId = providerId,
        description = description,
    )

    private fun version(id: String, name: String, number: String) = ResourceVersion(
        id = id,
        name = name,
        number = number,
        gameVersions = listOf("1.21.1"),
        loaders = listOf("fabric"),
        files = emptyList(),
        dependencies = emptyList(),
        serverCompatible = true,
    )

    private fun resourceState(
        instance: DaemonInstance = DaemonInstance(1, "测试实例", core = "fabric-1.21.1"),
    ) = DesktopState(
        selectedId = 1,
        connections = listOf(ConnectionItem(1, "演示节点")),
        instances = listOf(instance),
        resourceInstance = instance,
        resourceQuery = "sodium",
        resourceTargetVersion = "1.21.1",
        resourceTargetLoader = "fabric",
    )

    @Test
    fun filteredPageCanContinueUntilAllSourcesAreExhausted() {
        val actions = mutableListOf<Boolean>()
        var state by mutableStateOf(
            resourceState().copy(resourceHasSearched = true, resourceOffsets = mapOf("modrinth" to 30)),
        )
        compose.setContent { RolithaxWindowsTheme { DesktopLayoutFixture(state) { actions += it } } }
        compose.onNodeWithText("没有找到匹配的资源", substring = true).assertDoesNotExist()
        compose.onNodeWithText("继续扫描兼容资源").performClick()
        compose.runOnIdle { state = state.copy(resourceProjects = listOf(project("one", "Example"))) }
        compose.onNodeWithText("加载更多资源").performClick()
        compose.runOnIdle { state = state.copy(resourceOffsets = emptyMap()) }
        compose.onNodeWithText("加载更多资源").assertDoesNotExist()
        assertEquals(listOf(true, true), actions)
    }

    @Test
    fun resourceListShowsSearchCardsAndProviderMeta() {
        val sodium = project("sodium", "Sodium")
        val jei = project("238222", "JEI", providerId = "curseforge")
        val state = resourceState().copy(
            resourceProjects = listOf(sodium, jei),
            resourceHasSearched = true,
        )
        compose.setContent { RolithaxWindowsTheme { DesktopLayoutFixture(state) } }

        compose.onNodeWithText("安装清单 (0)").assertExists()
        compose.onNodeWithText("点击资源进入详情，无需选择版本；安装前自动解析兼容版本、依赖与冲突。").assertExists()
        compose.onNodeWithText("搜索结果 (2)").assertExists()
        compose.onNodeWithText("Sodium").assertExists()
        compose.onNodeWithText("JEI").assertExists()
        compose.onNodeWithText("摘要-Sodium").assertExists()
        compose.onNodeWithText("摘要-JEI").assertExists()
        compose.onNodeWithText("作者：作者-sodium · Modrinth · 下载 1200").assertExists()
        compose.onNodeWithText("作者：作者-238222 · CurseForge · 下载 1200").assertExists()
        compose.onAllNodesWithText("查看详情 ›").assertCountEquals(2)
        compose.onNodeWithText("自动解析").assertIsNotEnabled()
        compose.onNodeWithText("确认安装").assertDoesNotExist()
    }

    @Test
    fun resourceCartShowsAutoDependenciesAndIssues() {
        val sodium = project("sodium", "Sodium")
        val fabricApi = project("fabric-api", "Fabric API")
        val resolution = ResourceResolution(
            entries = listOf(
                ResourceCartEntry(sodium, version("v-sodium", "Sodium 0.6.0", "0.6.0")),
                ResourceCartEntry(fabricApi, version("v-api", "Fabric API 0.100", "0.100")),
            ),
            issues = listOf(
                ResourceIssue(ResourceIssue.Severity.INFO, "已自动选择最新兼容版本"),
                ResourceIssue(ResourceIssue.Severity.WARNING, "存在可选更新"),
            ),
        )
        val state = resourceState().copy(
            resourceProjects = emptyList(),
            resourceHasSearched = true,
            resourceCart = listOf(sodium),
            resourceResolution = resolution,
        )
        compose.setContent { RolithaxWindowsTheme { DesktopLayoutFixture(state) } }

        compose.onNodeWithText("安装清单 (1)").assertExists()
        compose.onNodeWithText("Sodium").assertExists()
        compose.onNodeWithText("版本 Sodium 0.6.0", substring = true).assertExists()
        compose.onNodeWithText("自动选择的版本（根资源）").assertExists()
        compose.onNodeWithText("自动补齐的必需依赖 (1)").assertExists()
        compose.onNodeWithText("Fabric API").assertExists()
        compose.onNodeWithText("自动补齐依赖 · Modrinth · 模组 · 版本 Fabric API 0.100").assertExists()
        compose.onNodeWithText("INFO").assertExists()
        compose.onNodeWithText("WARNING").assertExists()
        compose.onNodeWithText("已自动选择最新兼容版本").assertExists()
        compose.onNodeWithText("确认安装").assertIsEnabled()
        compose.onNodeWithText("自动解析").assertExists()
    }

    @Test
    fun blockedResolutionDisablesInstallAndIsDismissible() {
        val sodium = project("sodium", "Sodium")
        val blocked = ResourceResolution(
            entries = emptyList(),
            issues = listOf(ResourceIssue(ResourceIssue.Severity.BLOCKING, "缺少必需依赖：Fabric API")),
        )
        val state = resourceState().copy(
            resourceProjects = listOf(sodium),
            resourceHasSearched = true,
            resourceCart = listOf(sodium),
            resourceResolution = blocked,
        )
        compose.setContent { RolithaxWindowsTheme { DesktopLayoutFixture(state) } }

        compose.onNodeWithText("BLOCKING").assertExists()
        compose.onNodeWithText("缺少必需依赖：Fabric API").assertExists()
        compose.onNodeWithText("确认安装").assertIsNotEnabled()
        compose.onNodeWithText("解析被阻断，无法安装；请根据以上说明调整清单或目标后重新自动解析。").assertExists()
        compose.onNodeWithText("取消").performClick()
    }

    @Test
    fun detailPageShowsTargetRetryAndCleanedDescription() {
        val detail = project(
            id = "luckperms",
            name = "LuckPerms",
            type = "plugin",
            description = "<h1>介绍</h1><p><strong>权限</strong>管理 &amp; 更多</p><script>alert('x')</script>",
        )
        val state = resourceState(DaemonInstance(1, "测试实例", core = "paper-1.21.1")).copy(
            resourceTargetLoader = "paper",
            resourceProject = detail,
            resourceDetailLoading = false,
        )
        compose.setContent { RolithaxWindowsTheme { DesktopLayoutFixture(state) } }

        compose.onNodeWithText("← 返回资源列表").assertExists()
        compose.onNodeWithText("LuckPerms").assertExists()
        compose.onNodeWithText("插件").assertExists()
        compose.onNodeWithText("安装目标：测试实例").assertExists()
        compose.onNodeWithText("Minecraft 1.21.1 · 加载器 paper").assertExists()
        compose.onNodeWithText("加入安装清单").assertExists()
        compose.onNodeWithText("资源介绍").assertExists()
        compose.onNodeWithText("权限管理 & 更多", substring = true).assertExists()
        compose.onNodeWithText("<h1>", substring = true).assertDoesNotExist()
        compose.onNodeWithText("alert", substring = true).assertDoesNotExist()
    }

    @Test
    fun detailFailureShowsErrorAndRetry() {
        val detail = project("luckperms", "LuckPerms", type = "plugin")
        val state = resourceState().copy(
            resourceProject = detail,
            resourceDetailLoading = false,
            resourceDetailError = "加载资源详情失败，请检查网络后重试。",
        )
        compose.setContent { RolithaxWindowsTheme { DesktopLayoutFixture(state) } }

        compose.onNodeWithText("加载资源详情失败，请检查网络后重试。").assertExists()
        compose.onNodeWithText("重试加载详情").assertExists()
        compose.onNodeWithText("从安装清单移除").assertDoesNotExist()
    }

    @Test
    fun resourceListShowsMcimProviderOptionExplanationAndAllowsNonModTypes() {
        val plugin = project("luckperms", "LuckPerms", type = "plugin", providerId = "modrinth")
        val state = resourceState().copy(
            resourceProviderId = "mcim",
            resourceType = "plugin",
            resourceProjects = listOf(plugin),
            resourceHasSearched = true,
        )
        compose.setContent { RolithaxWindowsTheme { DesktopLayoutFixture(state) } }

        compose.onNodeWithText("来源：MCIM 国内镜像").assertExists()
        compose.onNodeWithText("类型：插件").assertExists()
        compose.onNodeWithText("来源：MCIM 国内镜像（按 Modrinth / CurseForge 归源） · 仅显示服务端可用项").assertExists()
        compose.onNodeWithText("搜索只走国内镜像接口", substring = true).assertExists()
        compose.onNodeWithText("CurseForge v1 镜像仅模组", substring = true).assertExists()
        // 结果仍按 canonical provider 展示，说明 mcim 只是搜索来源。
        compose.onNodeWithText("作者：作者-luckperms · Modrinth · 下载 1200").assertExists()
        compose.onNodeWithText("LuckPerms").assertExists()
        compose.onNodeWithText("插件").assertExists()
    }

    @Test
    fun providerDropdownOffersMcimDomesticMirror() {
        val state = resourceState().copy(resourceHasSearched = true, resourceProjects = emptyList())
        compose.setContent { RolithaxWindowsTheme { DesktopLayoutFixture(state) } }

        compose.onNodeWithText("来源：全部来源").performClick()
        compose.onNodeWithText("MCIM 国内镜像").assertExists()
        compose.onNodeWithText("Modrinth").assertExists()
        compose.onNodeWithText("CurseForge").assertExists()
        compose.onNodeWithText("MCIM 国内镜像是独立来源", substring = true).assertExists()
    }
}
