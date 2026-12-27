package com.wludy.rolithax.launcher.data.resources

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceFilterPolicyTest {
    private fun project(provider: String, serverCompatible: Boolean = false, type: String = "mod") = ResourceProject(
        id = "p",
        name = "P",
        summary = "",
        author = "",
        iconUrl = null,
        downloads = 0,
        updatedAt = "",
        type = type,
        loaders = listOf("fabric"),
        gameVersions = listOf("1.21.1"),
        serverCompatible = serverCompatible,
        providerId = provider,
    )

    @Test
    fun curseForgeApproximateServerCompatibilityDoesNotHideProjectInAllSources() {
        val filter = ResourceFilter(type = "mod", gameVersion = "1.21.1", loader = "fabric", serverOnly = true, providerId = "all")
        assertTrue(keepResourceForFilter(project("curseforge", serverCompatible = false), filter))
        assertTrue(keepResourceForFilter(project("curseforge", serverCompatible = true), filter))
    }

    @Test
    fun modrinthAndTypeFiltersRemainStrict() {
        val serverOnly = ResourceFilter(type = "mod", gameVersion = "1.21.1", loader = "fabric", serverOnly = true, providerId = "all")
        assertFalse(keepResourceForFilter(project("modrinth", serverCompatible = false), serverOnly))
        assertTrue(keepResourceForFilter(project("modrinth", serverCompatible = true), serverOnly))
        assertFalse(keepResourceForFilter(project("curseforge", type = "plugin"), serverOnly))
        val anyClient = serverOnly.copy(serverOnly = false)
        assertTrue(keepResourceForFilter(project("modrinth", serverCompatible = false), anyClient))
    }

    @Test
    fun mcimProjectsKeepCanonicalProviderFilteringRules() {
        val mcim = ResourceFilter(type = "mod", gameVersion = "1.21.1", loader = "fabric", serverOnly = true, providerId = "mcim")
        // MCIM 返回的 CurseForge 项目仍按 CF 规则不被项目级近似值隐藏；Modrinth 项目仍严格按适配服务端过滤。
        assertTrue(keepResourceForFilter(project("curseforge", serverCompatible = false), mcim))
        assertFalse(keepResourceForFilter(project("modrinth", serverCompatible = false), mcim))
        assertTrue(keepResourceForFilter(project("modrinth", serverCompatible = true), mcim))
        assertFalse(keepResourceForFilter(project("curseforge", type = "plugin"), mcim))
        assertFalse(keepResourceForFilter(project("modrinth", type = "plugin"), mcim))
        assertTrue(keepResourceForFilter(project("modrinth", serverCompatible = false), mcim.copy(serverOnly = false)))
    }
}
