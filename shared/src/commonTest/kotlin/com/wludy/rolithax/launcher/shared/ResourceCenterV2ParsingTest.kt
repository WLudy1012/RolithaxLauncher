package com.wludy.rolithax.launcher.shared

import com.wludy.rolithax.launcher.data.resources.ResourceDependency
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResourceCenterV2ParsingTest {
    private val sha1 = "b".repeat(40)

    private fun cfFile(
        downloadUrl: String? = "https://edge.forgecdn.net/files/1/350/mod.jar",
        fileName: String = "mod.jar",
        hashAlgo: Int = 1,
        hashValue: String? = sha1,
        fileLength: Long = 700,
        isAvailable: Boolean? = true,
        fileId: Int = 350,
    ): JsonObject = buildJsonObject {
        put("id", fileId)
        put("displayName", "Mod 2.0")
        put("fileName", fileName)
        if (downloadUrl != null) put("downloadUrl", downloadUrl)
        put("fileLength", fileLength)
        if (isAvailable != null) put("isAvailable", isAvailable)
        put("gameVersions", buildJsonArray { add("26.1"); add("NeoForge"); add("Java 25") })
        put("hashes", buildJsonArray {
            add(buildJsonObject {
                put("algo", hashAlgo)
                if (hashValue != null) put("value", hashValue)
            })
        })
        put("dependencies", buildJsonArray {
            add(buildJsonObject { put("modId", 12); put("relationType", 3) })
            add(buildJsonObject { put("modId", 21); put("relationType", 5) })
            add(buildJsonObject { put("modId", 22); put("relationType", 1) })
            add(buildJsonObject { put("modId", 23); put("relationType", 6) })
            add(buildJsonObject { put("modId", 24); put("relationType", 2) })
            add(buildJsonObject { put("modId", 0); put("relationType", 3) })
        })
    }

    @Test
    fun curseForgeFileMapsMetadataDependenciesAndServerTags() {
        val version = parseCurseForgeFile(cfFile())!!
        assertEquals("350", version.id)
        assertEquals("Mod 2.0", version.name)
        assertEquals("Mod 2.0", version.number)
        assertEquals(listOf("26.1"), version.gameVersions)
        assertEquals(listOf("neoforge"), version.loaders)
        assertEquals("sha1:$sha1", version.files.single().sha512)
        assertEquals(700L, version.files.single().size)
        assertTrue(version.files.single().primary)
        assertEquals("https://edge.forgecdn.net/files/1/350/mod.jar", version.files.single().url)
        assertTrue(version.serverCompatible)
        assertEquals(
            listOf(
                ResourceDependency("12", null, "required"),
                ResourceDependency("21", null, "incompatible"),
                ResourceDependency("22", null, "embedded"),
                ResourceDependency("23", null, "embedded"),
                ResourceDependency("24", null, "optional"),
            ),
            version.dependencies,
        )
        assertNull(version.releaseType)
        assertNull(version.publishedAt)

        assertFalse(curseForgeFileTagsServerCompatible(listOf("Client")))
        assertTrue(curseForgeFileTagsServerCompatible(listOf("Client", "Server")))
        assertTrue(curseForgeFileTagsServerCompatible(listOf("Server")))
        assertTrue(curseForgeFileTagsServerCompatible(emptyList()))
    }

    @Test
    fun curseForgeFileFallsBackToDirectUrlAndRejectsUnsafeDownloadMetadata() {
        assertEquals(
            "https://edge.forgecdn.net/files/0/350/mod.jar",
            parseCurseForgeFile(cfFile(downloadUrl = null))?.files?.single()?.url,
        )
        assertEquals(
            "https://edge.forgecdn.net/files/0/350/mod.jar",
            parseCurseForgeFile(cfFile(downloadUrl = "  "))?.files?.single()?.url,
        )
        // 已允许的镜像/官方 CDN 主机原样保留。
        assertEquals(
            "https://mod.mcimirror.top/files/1/350/mod.jar",
            parseCurseForgeFile(cfFile(downloadUrl = "https://mod.mcimirror.top/files/1/350/mod.jar"))?.files?.single()?.url,
        )
        assertEquals(
            "https://v2.mirrors.mslmc.cn/resources/curseforge/1/350/mod.jar",
            parseCurseForgeFile(
                cfFile(downloadUrl = "https://v2.mirrors.mslmc.cn/resources/curseforge/1/350/mod.jar"),
            )?.files?.single()?.url,
        )
        assertEquals(
            "https://mediafilez.forgecdn.net/files/1/350/mod.jar",
            parseCurseForgeFile(cfFile(downloadUrl = "https://mediafilez.forgecdn.net/files/1/350/mod.jar"))?.files?.single()?.url,
        )

        // 不安全的域名/协议/端口/凭据一律拒绝，即使 fileId 能构造出合法直链。
        for (unsafe in listOf(
            "https://edge.forgecdn.net.example.org/mod.jar",
            "http://edge.forgecdn.net/files/1/350/mod.jar",
            "https://user@edge.forgecdn.net/files/1/350/mod.jar",
            "https://edge.forgecdn.net:8443/files/1/350/mod.jar",
            "https://cdn.modrinth.com/data/x/mod.jar",
            "https://evil.example/files/1/350/mod.jar",
            "not a url",
        )) {
            assertNull(parseCurseForgeFile(cfFile(downloadUrl = unsafe)), "应拒绝下载地址：$unsafe")
        }

        // 缺失/错误 SHA-1 时 fail-closed。
        assertNull(parseCurseForgeFile(cfFile(hashAlgo = 2)))
        assertNull(parseCurseForgeFile(cfFile(hashValue = null)))
        assertNull(parseCurseForgeFile(cfFile(hashValue = "not-sha1")))
        assertNull(parseCurseForgeFile(cfFile(hashValue = "c".repeat(32))))

        // 不安全或不符合 .jar 约束的文件名。
        for (unsafeName in listOf("../evil.jar", "dir/mod.jar", "dir\\mod.jar", "mod.zip", "a:b.jar", "a?b.jar", "a#b.jar", " mod.jar", "  ")) {
            assertNull(parseCurseForgeFile(cfFile(fileName = unsafeName)), "应拒绝文件名：$unsafeName")
        }
        assertNull(parseCurseForgeFile(cfFile(downloadUrl = null, fileName = "../evil.jar")))

        // 其它无效元数据。
        assertNull(parseCurseForgeFile(cfFile(fileLength = 0)))
        assertNull(parseCurseForgeFile(cfFile(isAvailable = false)))
        assertNull(parseCurseForgeFile(cfFile(fileId = 0)))
    }

    @Test
    fun modrinthVersionUsesStrongestDigestAndMrpackLoadersInFacets() {
        val version = parseModrinthVersion(
            Json.parseToJsonElement(
                """{"id":"v1","name":"1.0","version_number":"1.0.0","version_type":"beta",
                   "date_published":"2025-01-01T00:00:00Z","game_versions":["1.21.1"],"loaders":["mrpack","fabric"],
                   "dependencies":[{"project_id":"dep","version_id":null,"dependency_type":"required"}],
                   "files":[{"filename":"pack.mrpack","url":"https://cdn.modrinth.com/data/p/pack.mrpack",
                     "hashes":{"sha256":"${"c".repeat(64)}","sha1":"${"d".repeat(40)}"},"size":12,"primary":true}]}""",
            ).jsonObject,
            "modpack",
        )!!
        assertEquals("sha256:${"c".repeat(64)}", version.files.single().sha512)
        assertEquals(listOf("fabric"), version.loaders)
        assertEquals(listOf("1.21.1"), version.gameVersions)
        assertEquals("beta", version.releaseType)
        assertEquals("2025-01-01T00:00:00Z", version.publishedAt)
        assertEquals(listOf(ResourceDependency("dep", null, "required")), version.dependencies)
        assertTrue(version.serverCompatible)

        val modpackFacets = buildModrinthSearchFacets("modpack", "1.21.1", "fabric")
        assertTrue(modpackFacets.contains("project_types:modpack"), modpackFacets)
        assertTrue(modpackFacets.contains("mrpack_loaders:fabric"), modpackFacets)
        assertFalse(modpackFacets.contains("\"loaders:fabric\""), modpackFacets)
        assertTrue(modpackFacets.contains("game_versions:1.21.1"), modpackFacets)

        val datapackFacets = buildModrinthSearchFacets("datapack", "1.21.1", "fabric")
        assertTrue(datapackFacets.contains("project_types:datapack"), datapackFacets)
        assertFalse(datapackFacets.contains("loaders:"), datapackFacets)
    }

    @Test
    fun modrinthProjectParsesV2CategoriesAndEnvironmentCompat() {
        val json = Json.parseToJsonElement(
            """{"project_id":"P1","project_type":"mod","all_project_types":["plugin"],"slug":"essentialsx",
               "title":"EssentialsX","description":"Essential plugin suite","author":"mdcfe","downloads":1000,
               "categories":["bukkit","paper","economy"],"versions":["1.21.1"],"environment":["unknown"],
               "client_side":"unsupported","server_side":"required"}""",
        ).jsonObject
        val project = parseModrinthProject(json, fallbackType = "plugin", includeDescription = false)!!
        assertEquals("plugin", project.type)
        assertEquals("modrinth", project.providerId)
        assertEquals("essentialsx", project.slug)
        assertEquals("Essential plugin suite", project.summary)
        assertNull(project.description)
        assertTrue(project.loaders.containsAll(listOf("bukkit", "paper")))
        assertEquals(listOf("1.21.1"), project.gameVersions)
        assertTrue(project.serverCompatible)
        assertFalse(project.clientCompatible)
        assertTrue("economy" !in project.loaders)
        assertEquals("plugin", parseModrinthProject(json, fallbackType = "", includeDescription = false)?.type)
    }
}
