package com.wludy.rolithax.launcher.data.resources

import com.wludy.rolithax.launcher.data.remote.MslServerCoreApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** 可选真实网络冒烟：仅在 ROLITHAX_LIVE_RESOURCE_TEST=1 时运行，不参与常态 CI。 */
class ResourceLiveSmokeTest {
    @Test
    fun liveCurseForgeMirrorAutoResolvesServerMod(): Unit = runBlocking {
        if (System.getenv("ROLITHAX_LIVE_RESOURCE_TEST") != "1") return@runBlocking
        val mslApi = Retrofit.Builder()
            .baseUrl("https://api.mslmc.cn/v4/")
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MslServerCoreApi::class.java)
        val cf = CurseForgeResourceProvider.create({ null }, mslApi, ResourceTranslatorFactory.create())
        val base = ResourceFilter("mod", gameVersion = "1.21.1", loader = "fabric", providerId = "curseforge")
        val page = cf.search(base.copy(query = "lithium"), 10, 0, null)
        println("[live] CF search hits=${page.projects.size}/${page.totalHits} names=${page.projects.take(3).map { it.name }}")
        assertTrue("CurseForge 镜像应返回搜索结果", page.projects.isNotEmpty())
        val project = page.projects.first { it.slug.equals("lithium", true) || it.name.contains("Lithium", true) }
        val detail = cf.project(project.id)
        println("[live] CF detail=${detail?.name} description=${detail?.description?.length} provider=${detail?.providerId}")
        assertNotNull(detail)
        val versions = cf.versions(project.id, base.copy(serverOnly = false))
        println("[live] CF versions=${versions.size} top=${versions.take(3).map { "${it.number}/${it.releaseType}/server=${it.serverCompatible}" }}")
        assertTrue(versions.isNotEmpty())

        val providerCatalog = object : ResourceCatalog {
            override suspend fun project(providerId: String, projectId: String): ResourceProject? =
                if (providerId == CURSEFORGE_PROVIDER_ID) cf.project(projectId) else null

            override suspend fun versions(providerId: String, project: ResourceProject, filter: ResourceFilter): List<ResourceVersion> =
                if (providerId == CURSEFORGE_PROVIDER_ID) cf.versions(project.id, filter) else emptyList()

            override suspend fun projectIdForVersion(providerId: String, versionId: String): String? = null
        }
        val holder = ResourceCartEntry(project, ResourceVersion("__auto__", "", "", emptyList(), emptyList(), emptyList(), emptyList(), false), CURSEFORGE_PROVIDER_ID)
        val result = ResourceResolver(providerCatalog).resolve(listOf(holder), "1.21.1", "fabric")
        println("[live] resolve entries=${result.entries.map { "${it.project.name}:${it.version.number}" }} issues=${result.issues.map { "${it.severity}:${it.message}" }}")
        assertTrue("真实 CF 数据应能自动解析 Lithium", result.entries.any { it.project.id == project.id })
        assertTrue(result.issues.none { it.severity == ResourceIssue.Severity.BLOCKING })
    }

    @Test
    fun liveModrinthMirrorParsesAndResolves(): Unit = runBlocking {
        if (System.getenv("ROLITHAX_LIVE_RESOURCE_TEST") != "1") return@runBlocking
        val mirror = Retrofit.Builder()
            .baseUrl("https://mod.mcimirror.top/modrinth/v2/")
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ModrinthApi::class.java)
        val modrinth = ModrinthResourceProvider(mirror, translator = ResourceTranslatorFactory.create())
        val base = ResourceFilter("mod", query = "lithium", gameVersion = "1.21.1", loader = "fabric", providerId = "modrinth")
        val page = modrinth.search(base, 10, 0, null)
        println("[live] Modrinth mirror hits=${page.projects.size} names=${page.projects.take(3).map { it.name }}")
        assertTrue("Modrinth 镜像应返回搜索结果", page.projects.isNotEmpty())
        val project = page.projects.first()
        val versions = modrinth.versions(project.id, base.copy(serverOnly = false))
        println("[live] Modrinth mirror versions=${versions.size} top=${versions.take(2).map { "${it.number}/${it.releaseType}" }}")
        assertTrue(versions.isNotEmpty())
        val detail = modrinth.project(project.id)
        println("[live] Modrinth mirror detail=${detail?.name} desc=${detail?.description?.length}")
        assertNotNull(detail)
    }
}
