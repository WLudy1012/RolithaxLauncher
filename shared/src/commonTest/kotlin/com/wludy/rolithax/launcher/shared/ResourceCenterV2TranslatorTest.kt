package com.wludy.rolithax.launcher.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ResourceCenterV2TranslatorTest {
    @Test
    fun mcimTranslatorPostsBatchRequestsAndParsesResponses() = runTest {
        val bodies = mutableMapOf<String, String>()
        val http = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/translate/modrinth" -> {
                    assertEquals("mod.mcimirror.top", request.url.host)
                    assertEquals("POST", request.method.value)
                    bodies["modrinth"] = request.body.toByteArray().decodeToString()
                    respond("""[{"project_id":"P1","translated":"高性能渲染器"},{"project_id":"P2","translated":"  "}]""")
                }
                "/translate/curseforge" -> {
                    assertEquals("mod.mcimirror.top", request.url.host)
                    assertEquals("POST", request.method.value)
                    bodies["curseforge"] = request.body.toByteArray().decodeToString()
                    respond("""[{"modid":31,"translated":"中文简介"},{"modid":32,"translated":""}]""")
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        try {
            val translator = McimResourceSummaryTranslator(http)
            withContext(Dispatchers.Default) {
                assertEquals(mapOf("P1" to "高性能渲染器"), translator.translateModrinth(listOf("P1", "P2", "P1")))
                assertEquals(mapOf(31 to "中文简介"), translator.translateCurseForge(listOf(31, 32, 31)))
            }

            val modrinthRequest = Json.parseToJsonElement(bodies.getValue("modrinth")).jsonObject
            assertEquals(
                listOf("P1", "P2"),
                modrinthRequest.getValue("project_ids").jsonArray.map { it.jsonPrimitive.content },
            )
            val curseForgeRequest = Json.parseToJsonElement(bodies.getValue("curseforge")).jsonObject
            assertEquals(
                listOf("31", "32"),
                curseForgeRequest.getValue("modids").jsonArray.map { it.jsonPrimitive.content },
            )
        } finally {
            http.close()
        }
    }

    @Test
    fun clientAppliesDefaultTranslationToCurseForgeSearchAndIgnoresBlankTranslations() = runResourceHttpTest {
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.mslmc.cn" -> respond("""{"code":200,"data":"bW9jay1jZi10b2tlbi14eXo="}""")
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/search" -> respond(
                    """{"data":[
                      {"id":31,"classId":6,"name":"One","slug":"one","summary":"English one",
                       "latestFilesIndexes":[{"gameVersion":"1.21.1","modLoader":4}]},
                      {"id":32,"classId":6,"name":"Two","slug":"two","summary":"English two",
                       "latestFilesIndexes":[{"gameVersion":"1.21.1","modLoader":4}]}
                    ],"pagination":{"resultCount":2,"totalCount":2}}""",
                )
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/translate/curseforge" ->
                    respond("""[{"modid":31,"translated":"中文一"},{"modid":32,"translated":" "}]""")
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http) // translator = null → 默认 MCIM 翻译
        try {
            withContext(Dispatchers.Default) {
                val projects = client.search("", "mod", "1.21.1", "fabric", providerId = "curseforge")
                assertEquals(listOf("中文一", "English two"), projects.map { it.summary })
            }
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun translationFailuresKeepOriginalSummariesInSearch() = runResourceHttpTest {
        var translateCalls = 0
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/search" -> respond(
                    """{"hits":[{"project_id":"P1","project_types":["mod"],"slug":"sodium","title":"Sodium",
                       "summary":"Fast renderer","description":"Fast renderer","categories":["fabric"],
                       "loaders":["fabric"],"game_versions":["1.21.1"]}]}""",
                )
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/translate/modrinth" -> {
                    translateCalls++
                    respond("", HttpStatusCode.ServiceUnavailable)
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http)
        try {
            val projects = withContext(Dispatchers.Default) {
                client.search("sodium", "mod", providerId = "modrinth")
            }
            assertEquals("Fast renderer", projects.single().summary)
            assertEquals(1, translateCalls)
        } finally {
            client.close()
            http.close()
        }

        val throwingHttp = HttpClient(MockEngine {
            respond(
                """{"hits":[{"project_id":"P2","project_types":["mod"],"slug":"iris","title":"Iris",
                   "summary":"Shaders","description":"Shaders","categories":["fabric"],"loaders":["fabric"],
                   "game_versions":["1.21.1"]}]}""",
            )
        })
        val throwingTranslator = object : ResourceSummaryTranslator {
            override suspend fun translateModrinth(ids: List<String>): Map<String, String> =
                throw IllegalStateException("translation offline")
        }
        val throwingClient = ResourceCenterV2Client(throwingHttp, throwingTranslator)
        try {
            assertEquals("Shaders", throwingClient.search("iris", "mod", providerId = "modrinth").single().summary)
        } finally {
            throwingClient.close()
            throwingHttp.close()
        }
    }

    @Test
    fun translatorTimeoutAndMalformedResponsesReturnEmptyMaps() = runResourceHttpTest {
        val malformed = HttpClient(MockEngine { respond("not-json") })
        try {
            val translator = McimResourceSummaryTranslator(malformed)
            assertTrue(translator.translateModrinth(listOf("P1")).isEmpty())
            assertTrue(translator.translateCurseForge(listOf(31)).isEmpty())
        } finally {
            malformed.close()
        }
        val failing = HttpClient(MockEngine { respond("", HttpStatusCode.InternalServerError) })
        try {
            val translator = McimResourceSummaryTranslator(failing)
            assertTrue(translator.translateModrinth(listOf("P1")).isEmpty())
        } finally {
            failing.close()
        }
        // 自定义 translator 抛 CancellationException 时客户端应透传取消，而不是吞掉。
        val cancelHttp = HttpClient(MockEngine {
            respond(
                """{"hits":[{"project_id":"P3","project_types":["mod"],"slug":"sodium","title":"Sodium",
                   "summary":"Fast","description":"Fast","categories":["fabric"],"loaders":["fabric"],
                   "game_versions":["1.21.1"]}]}""",
            )
        })
        val cancelling = object : ResourceSummaryTranslator {
            override suspend fun translateModrinth(ids: List<String>): Map<String, String> {
                throw kotlinx.coroutines.CancellationException("translate cancelled")
            }
        }
        val cancelClient = ResourceCenterV2Client(cancelHttp, cancelling)
        try {
            assertFailsWith<kotlinx.coroutines.CancellationException> {
                cancelClient.search("sodium", "mod", providerId = "modrinth")
            }
        } finally {
            cancelClient.close()
            cancelHttp.close()
        }
    }
}
