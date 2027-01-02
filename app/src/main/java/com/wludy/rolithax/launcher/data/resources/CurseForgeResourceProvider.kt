package com.wludy.rolithax.launcher.data.resources

import com.wludy.rolithax.launcher.data.remote.ApiClient
import com.wludy.rolithax.launcher.data.remote.MslServerCoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal const val CURSEFORGE_PROVIDER_ID = "curseforge"
private const val MINECRAFT = 432
private const val MODS_CLASS = 6
private const val MAX_FILES_PAGE = 50
private const val MAX_SEARCH_WINDOW = 10_000
private const val MAX_FILE_PAGES = 10
private const val OFFICIAL_API_BASE = "https://api.curseforge.com/v1/"
private const val MIRROR_API_BASE = "https://mod.mcimirror.top/curseforge/v1/"
internal const val CURSEFORGE_PUBLIC_TOKEN_TTL_MILLIS = 12L * 60 * 60 * 1000
internal const val CURSEFORGE_PUBLIC_TOKEN_FAILURE_BACKOFF_MILLIS = 30L * 1000
private val loaders = mapOf("forge" to 1, "liteloader" to 3, "fabric" to 4, "quilt" to 5, "neoforge" to 6)
private val sha1Pattern = Regex("[a-fA-F0-9]{40}")
private val releaseVersion = Regex("(?:[ab])?\\d+\\.\\d+(?:\\.\\d+)?(?:[- ].+)?|\\d{2}w\\d{2}[a-z]")

internal class CurseForgeResourceProvider(
    private val api: CurseForgeApi,
    private val mirrorApi: CurseForgeApi? = null,
    private val readUserKey: suspend () -> String? = { null },
    private val publicTokens: CurseForgeTokenSource? = null,
    private val translator: ResourceTranslator = NoopResourceTranslator,
    private val mirrorOnly: Boolean = false,
) : ResourceProvider {
    /** 兼容旧构造：只使用官方 API 与用户 Key。 */
    constructor(api: CurseForgeApi, readApiKey: suspend () -> String?) : this(
        api = api,
        readUserKey = readApiKey,
    )

    override val id = CURSEFORGE_PROVIDER_ID

    override suspend fun search(filter: ResourceFilter, limit: Int, offset: Int, etag: String?): ResourceSearchPage {
        if (filter.type != "mod" || offset >= MAX_SEARCH_WINDOW) return ResourceSearchPage(emptyList(), 0, 0, null)
        val gameVersion = filter.gameVersion.takeIf(String::isNotBlank)
        val loader = loaders[filter.loader.lowercase()].takeIf { gameVersion != null }
        val page = requestWithFallback(notFoundIsFinal = false) { cfApi, key, route ->
            val body = cfApi.search(
                key, MINECRAFT, MODS_CLASS, filter.query.trim().takeIf(String::isNotBlank), gameVersion, loader,
                offset, limit.coerceIn(1, minOf(MAX_FILES_PAGE, MAX_SEARCH_WINDOW - offset)),
            ).requireBody(route)
            if (body.data == null) throw IllegalStateException(route.phrase("未返回搜索结果"))
            body
        }
        val records = page.data.orEmpty()
        val projects = translateSummaries(records.mapNotNull(CurseForgeProject::toDomain))
        return ResourceSearchPage(
            projects,
            searchTotal(page.pagination?.totalCount, offset, records.size, minOf(limit, MAX_FILES_PAGE))
                .coerceAtMost(MAX_SEARCH_WINDOW),
            records.size,
            null,
        )
    }

    override suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion> {
        if (filter.type != "mod") return emptyList()
        val project = projectId.toIntOrNull()?.takeIf { it > 0 } ?: return emptyList()
        val gameVersion = filter.gameVersion.takeIf(String::isNotBlank)
        val loader = loaders[filter.loader.lowercase()].takeIf { gameVersion != null }
        val versions = mutableListOf<ResourceVersion>()
        var offset = 0
        repeat(MAX_FILE_PAGES) {
            val page = requestWithFallback(notFoundIsFinal = false) { cfApi, key, route ->
                val body = cfApi.files(key, project, gameVersion, loader, offset, MAX_FILES_PAGE).requireBody(route)
                if (body.data == null) throw IllegalStateException(route.phrase("未返回文件列表"))
                body
            }
            val records = page.data.orEmpty()
            versions += records.mapNotNull(CurseForgeFile::toDomain).filter(filter::matchesVersion)
            offset += page.pagination?.resultCount?.takeIf { it > 0 } ?: records.size
            if (records.isEmpty() || offset >= (page.pagination?.totalCount ?: offset)) return versions.distinctBy { it.id }
        }
        return versions.distinctBy { it.id }
    }

    override suspend fun project(projectId: String): ResourceProject? {
        val id = projectId.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val body = try {
            // 详情镜像 404 可能只是 MCIM 缺项，继续回退官方 API；只有两条路由都失败才抛错供详情页重试。
            requestWithFallback(notFoundIsFinal = false) { cfApi, key, route ->
                cfApi.project(key, id).requireBody(route, notFound = true)
            }
        } catch (_: CurseForgeNotFound) {
            return null
        }
        val project = body.data?.toDomain() ?: return null
        val description = try {
            requestWithFallback(notFoundIsFinal = false) { cfApi, key, route ->
                // 显式包一层成功结果：200 且 data=null 是“确认无介绍”，不能当作请求失败而继续回退/报无 Key。
                CurseForgeDescriptionResult(cfApi.description(key, id).requireBody(route, notFound = true).data)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: CurseForgeAllRoutesNotFound) {
            // 只有两条路由都明确 404（确认没有介绍）才降级；5xx/网络失败必须抛给详情页重试。
            null
        }?.text
        val summary = translatedSummaries(listOf(id))[id]?.takeIf(String::isNotBlank) ?: project.summary
        return project.copy(
            summary = summary,
            description = description?.takeIf(String::isNotBlank),
        )
    }

    override suspend fun projectIdForVersion(versionId: String): String? = null

    private suspend fun translateSummaries(projects: List<ResourceProject>): List<ResourceProject> {
        if (projects.isEmpty()) return projects
        val translated = translatedSummaries(projects.mapNotNull { it.id.toIntOrNull() })
        if (translated.isEmpty()) return projects
        return projects.map { project ->
            val text = project.id.toIntOrNull()?.let(translated::get)?.takeIf(String::isNotBlank)
            if (text != null) project.copy(summary = text) else project
        }
    }

    private suspend fun translatedSummaries(ids: List<Int>): Map<Int, String> {
        if (ids.isEmpty()) return emptyMap()
        return try {
            translator.translateCurseForge(ids.distinct())
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    /**
     * 路由规则：
     * - 有用户 Key：官方 API（用户 Key）→ 镜像（公共令牌）；用户 Key 绝不发送给镜像。
     * - 无用户 Key：镜像（公共令牌）→ 官方 API（同一公共令牌）。
     * 公共令牌仅放 x-api-key 请求头，不写日志、不进错误信息；404 是否立即终结由 [notFoundIsFinal] 决定。
     */
    private suspend fun <T> requestWithFallback(
        notFoundIsFinal: Boolean = true,
        block: suspend (CurseForgeApi, String, Route) -> T,
    ): T {
        if (mirrorOnly) return requestMirrorOnly(notFoundIsFinal, block)
        val userKey = readUserKey()?.trim()?.takeIf(String::isNotEmpty)
        val failures = mutableListOf<String>()
        var sawNotFound = false
        var sawNonNotFoundFailure = false

        suspend fun attempt(route: Route, targetApi: CurseForgeApi, key: String, keyKind: KeyKind): T? = try {
            block(targetApi, key, route)
        } catch (error: CancellationException) {
            throw error
        } catch (error: CurseForgeNotFound) {
            if (notFoundIsFinal) throw error
            sawNotFound = true
            failures += describeFailure(route, error)
            null
        } catch (error: Throwable) {
            sawNonNotFoundFailure = true
            val status = (error as? CurseForgeHttpException)?.status
            if (keyKind == KeyKind.PUBLIC && (status == 401 || status == 403)) publicTokens?.invalidate(key)
            failures += describeFailure(route, error)
            null
        }

        if (userKey != null) {
            attempt(Route.OFFICIAL, api, userKey, KeyKind.USER)?.let { return it }
        }
        val tokenSource = publicTokens
        if (tokenSource != null) {
            val publicToken = try {
                tokenSource.token()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                sawNonNotFoundFailure = true
                failures += error.message?.takeIf(String::isNotBlank) ?: "CurseForge 公共令牌不可用"
                null
            }
            if (publicToken != null) {
                if (mirrorApi != null) {
                    attempt(Route.MIRROR, mirrorApi, publicToken, KeyKind.PUBLIC)?.let { return it }
                }
                if (userKey == null) {
                    attempt(Route.OFFICIAL, api, publicToken, KeyKind.PUBLIC)?.let { return it }
                }
            }
        }
        if (tokenSource == null && mirrorApi != null) {
            sawNonNotFoundFailure = true
            failures += "镜像回退不可用：缺少 CurseForge 公共令牌"
        }
        if (failures.isEmpty()) throw IllegalStateException("请先在资源来源中配置 CurseForge API Key")
        if (sawNotFound && !sawNonNotFoundFailure) throw CurseForgeAllRoutesNotFound(failures)
        throw IllegalStateException(failures.joinToString("；"))
    }

    /**
     * 仅走 MCIM CurseForge 镜像：只使用 MSLAPI 公共令牌，不读取用户 Key、不请求官方 API。
     * 供 `mcim` 来源搜索使用；官方 + 镜像的默认路由仍由 [requestWithFallback] 处理。
     */
    private suspend fun <T> requestMirrorOnly(
        notFoundIsFinal: Boolean,
        block: suspend (CurseForgeApi, String, Route) -> T,
    ): T {
        val mirror = mirrorApi ?: throw IllegalStateException("CurseForge 镜像不可用：缺少镜像接口配置")
        val tokenSource = publicTokens ?: throw IllegalStateException("CurseForge 镜像不可用：缺少 MSLAPI 公共令牌")
        val publicToken = tokenSource.token()
        return try {
            block(mirror, publicToken, Route.MIRROR)
        } catch (error: CancellationException) {
            throw error
        } catch (error: CurseForgeNotFound) {
            if (notFoundIsFinal) throw error
            throw CurseForgeAllRoutesNotFound(listOf(describeFailure(Route.MIRROR, error)))
        } catch (error: Throwable) {
            val status = (error as? CurseForgeHttpException)?.status
            if (status == 401 || status == 403) tokenSource.invalidate(publicToken)
            throw IllegalStateException(describeFailure(Route.MIRROR, error))
        }
    }

    companion object {
        /**
         * 生产入口：无用户 Key 时走 MCIM 镜像 + MSLAPI 公共令牌，失败回退官方；有用户 Key 时优先官方。
         * 公共令牌经 MSLAPI `software/cf_token` 获取并解码缓存 12 小时。
         */
        fun create(
            readUserKey: suspend () -> String?,
            mslApi: MslServerCoreApi,
            translator: ResourceTranslator = ResourceTranslatorFactory.create(),
            tokenSource: CurseForgeTokenSource? = null,
        ): CurseForgeResourceProvider {
            val client = apiClient()
            return CurseForgeResourceProvider(
                api = buildApi(client, OFFICIAL_API_BASE),
                mirrorApi = buildApi(client, MIRROR_API_BASE),
                readUserKey = readUserKey,
                publicTokens = tokenSource ?: CurseForgeTokenSource(fetchRaw = { fetchCurseForgePublicToken(mslApi) }),
                translator = translator,
            )
        }

        /**
         * 仅使用 MCIM CurseForge 镜像与 MSLAPI 公共令牌（不读取用户 Key、不请求官方 API）。
         * 搜索结果项目的 providerId 仍为规范化后的 `curseforge`，详情/版本/安装复用既有链路。
         */
        fun createMirrorOnly(
            mslApi: MslServerCoreApi,
            translator: ResourceTranslator = ResourceTranslatorFactory.create(),
            tokenSource: CurseForgeTokenSource? = null,
        ): CurseForgeResourceProvider {
            val client = apiClient()
            val mirror = buildApi(client, MIRROR_API_BASE)
            return CurseForgeResourceProvider(
                api = mirror,
                mirrorApi = mirror,
                publicTokens = tokenSource ?: CurseForgeTokenSource(fetchRaw = { fetchCurseForgePublicToken(mslApi) }),
                translator = translator,
                mirrorOnly = true,
            )
        }

        /** 兼容旧调用：只走官方 API 并使用用户配置的 Key。 */
        fun create(readApiKey: suspend () -> String?): CurseForgeResourceProvider =
            CurseForgeResourceProvider(api = buildApi(apiClient(), OFFICIAL_API_BASE), readApiKey = readApiKey)

        private fun apiClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder()
                    .header("User-Agent", ApiClient.USER_AGENT)
                    .header("Accept", "application/json")
                    .build())
            }
            .build()

        private fun buildApi(client: OkHttpClient, baseUrl: String): CurseForgeApi = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(CurseForgeApi::class.java)
    }
}

internal interface CurseForgeApi {
    @GET("mods/search?sortField=2&sortOrder=desc")
    suspend fun search(
        @Header("x-api-key") key: String,
        @Query("gameId") gameId: Int,
        @Query("classId") classId: Int,
        @Query("searchFilter") query: String?,
        @Query("gameVersion") gameVersion: String?,
        @Query("modLoaderType") loader: Int?,
        @Query("index") offset: Int,
        @Query("pageSize") limit: Int,
    ): Response<CurseForgePage<List<CurseForgeProject>>>

    @GET("mods/{id}")
    suspend fun project(@Header("x-api-key") key: String, @Path("id") id: Int): Response<CurseForgePage<CurseForgeProject>>

    @GET("mods/{id}/description")
    suspend fun description(
        @Header("x-api-key") key: String,
        @Path("id") id: Int,
    ): Response<CurseForgeDescription>

    @GET("mods/{id}/files")
    suspend fun files(
        @Header("x-api-key") key: String,
        @Path("id") id: Int,
        @Query("gameVersion") gameVersion: String?,
        @Query("modLoaderType") loader: Int?,
        @Query("index") offset: Int,
        @Query("pageSize") limit: Int,
    ): Response<CurseForgePage<List<CurseForgeFile>>>
}

internal data class CurseForgePage<T>(val data: T?, val pagination: CurseForgePagination? = null)
internal data class CurseForgePagination(val totalCount: Int, val resultCount: Int)
internal data class CurseForgeDescription(val data: String? = null)

internal data class CurseForgeProject(
    val id: Int,
    val classId: Int,
    val name: String?,
    val summary: String?,
    val authors: List<CurseForgeAuthor>?,
    val logo: CurseForgeLogo?,
    val downloadCount: Long,
    val dateModified: String?,
    val latestFilesIndexes: List<CurseForgeFileIndex>?,
    val slug: String? = null,
    val latestFiles: List<CurseForgeFile>? = null,
) {
    fun toDomain(): ResourceProject? {
        if (classId != MODS_CLASS || id <= 0 || name.isNullOrBlank()) return null
        val indexes = latestFilesIndexes.orEmpty()
        val latest = latestFiles.orEmpty()
        return ResourceProject(
            id = id.toString(),
            name = name,
            summary = summary.orEmpty(),
            author = authors?.firstOrNull()?.name.orEmpty(),
            iconUrl = logo?.thumbnailUrl,
            downloads = downloadCount,
            updatedAt = dateModified.orEmpty(),
            type = "mod",
            loaders = indexes.mapNotNull { file -> loaders.entries.firstOrNull { it.value == file.modLoader }?.key }.distinct(),
            gameVersions = indexes.mapNotNull { it.gameVersion }.distinct(),
            // 搜索结果的 latestFiles 带 Client/Server 环境标签：全部为仅客户端时，默认“适配服务端”即可过滤。
            // 无 latestFiles/无标签时保持未知兼容（true），最终由版本级标签与解析器决定。
            serverCompatible = if (latest.isEmpty()) true else latest.any { fileTagsServerCompatible(it.gameVersions.orEmpty()) },
            providerId = CURSEFORGE_PROVIDER_ID,
            slug = slug?.takeIf(String::isNotBlank),
        )
    }
}

internal data class CurseForgeAuthor(val name: String?)
internal data class CurseForgeLogo(val thumbnailUrl: String?)
internal data class CurseForgeFileIndex(val gameVersion: String?, val modLoader: Int?)

internal data class CurseForgeFile(
    val id: Int,
    val displayName: String?,
    val fileName: String?,
    val downloadUrl: String?,
    val fileLength: Long,
    val isAvailable: Boolean?,
    val gameVersions: List<String>?,
    val hashes: List<CurseForgeHash>?,
    val dependencies: List<CurseForgeDependency>?,
    val fileDate: String? = null,
    val releaseType: Int? = null,
) {
    fun toDomain(): ResourceVersion? {
        if (id <= 0 || fileLength <= 0 || isAvailable == false) return null
        val name = fileName?.takeIf { it.endsWith(".jar", ignoreCase = true) && ResourceMirrors.isSafeResourceFileName(it) }
            ?: return null
        val url = resolveDownloadUrl(name) ?: return null
        val hash = hashes.orEmpty().firstNotNullOfOrNull { digest ->
            digest.value?.takeIf { digest.algo == 1 && sha1Pattern.matches(it) }
        } ?: return null
        val tags = gameVersions.orEmpty()
        return ResourceVersion(
            id = id.toString(),
            name = displayName?.takeIf(String::isNotBlank) ?: name,
            // 稳定键是 id；number 用可读展示名，避免自动决策提示只显示数字 fileId。
            number = displayName?.takeIf(String::isNotBlank) ?: name,
            gameVersions = tags.filter { releaseVersion.matches(it) }.distinct(),
            loaders = tags.map { it.lowercase() }.filter { it in loaders }.distinct(),
            files = listOf(ResourceFile(name, url, "sha1:$hash", fileLength, primary = true)),
            dependencies = dependencies.orEmpty().filter { it.modId > 0 }.map {
                val type = when (it.relationType) {
                    3 -> "required"
                    5 -> "incompatible"
                    1, 6 -> "embedded"
                    else -> "optional"
                }
                ResourceDependency(it.modId.toString(), null, type)
            },
            serverCompatible = fileTagsServerCompatible(tags),
            publishedAt = fileDate?.takeIf(String::isNotBlank),
            releaseType = when (releaseType) {
                1 -> "release"
                2 -> "beta"
                3 -> "alpha"
                else -> null
            },
        )
    }

    private fun resolveDownloadUrl(name: String): String? {
        val raw = downloadUrl?.trim()?.takeIf(String::isNotEmpty)
        val candidate = raw ?: ResourceMirrors.curseforgeDirectUrl(id.toLong(), name) ?: return null
        val url = candidate.toHttpUrlOrNull() ?: return null
        return candidate.takeIf {
            url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
                url.host in ResourceMirrors.CURSEFORGE_DOWNLOAD_HOSTS
        }
    }
}

internal data class CurseForgeHash(val algo: Int, val value: String?)
internal data class CurseForgeDependency(val modId: Int, val relationType: Int)

private fun fileTagsServerCompatible(tags: List<String>): Boolean {
    val hasServerTag = tags.any { it.equals("Server", ignoreCase = true) }
    val hasClientTag = tags.any { it.equals("Client", ignoreCase = true) }
    return !hasClientTag || hasServerTag
}

private enum class Route(val label: String) {
    OFFICIAL("CurseForge 官方 API"),
    MIRROR("CurseForge 镜像"),
}

private enum class KeyKind { USER, PUBLIC }

private class CurseForgeNotFound : RuntimeException()

/** 两条路由都明确返回 404：仅这种“确认无介绍”场景允许调用方降级为空描述。 */
private class CurseForgeAllRoutesNotFound(private val failures: List<String>) :
    RuntimeException(failures.joinToString("；"))

/** 非空包装表示请求已成功（即使 data=null），避免把合法的空介绍当成尝试失败。 */
private class CurseForgeDescriptionResult(val text: String?)

private class CurseForgeHttpException(val status: Int, message: String) : RuntimeException(message)

internal class CurseForgeTokenFetchException(message: String) : RuntimeException(message)

private fun <T> Response<T>.requireBody(route: Route, notFound: Boolean = false): T {
    if (notFound && code() == 404) throw CurseForgeNotFound()
    if (!isSuccessful) throw CurseForgeHttpException(code(), statusMessage(route, code()))
    return body() ?: throw IllegalStateException(route.phrase("响应为空"))
}

private fun statusMessage(route: Route, code: Int): String = when (code) {
    401, 403 -> when (route) {
        Route.OFFICIAL -> route.phrase("拒绝请求（HTTP $code），请检查 API Key 和访问权限")
        Route.MIRROR -> route.phrase("拒绝请求（HTTP $code），公共令牌可能已失效，请稍后重试")
    }
    429 -> route.phrase("请求频率过高（HTTP 429），请稍后再试")
    404 -> route.phrase("未找到资源（HTTP 404）")
    in 500..599 -> route.phrase("暂时不可用（HTTP $code），请稍后重试")
    else -> route.phrase("请求失败（HTTP $code）")
}

private fun describeFailure(route: Route, error: Throwable): String = when (error) {
    is CurseForgeHttpException -> error.message ?: route.phrase("请求失败")
    is CurseForgeNotFound -> route.phrase("未找到资源（HTTP 404）")
    is IOException -> route.phrase("网络连接失败，请检查网络后重试")
    is IllegalStateException -> error.message?.takeIf(String::isNotBlank) ?: route.phrase("响应无效")
    else -> route.phrase("响应格式无效")
}

/** 官方 API 标签以英文缩写结尾，与后面的中文文案之间留一个空格；镜像标签直接拼接。 */
private fun Route.phrase(text: String): String = if (this == Route.OFFICIAL) "$label $text" else "$label$text"

/**
 * MSLAPI 公共令牌：`GET software/cf_token` 返回 Base64 文本，解码后作为 x-api-key。
 * 令牌只在内存缓存 12 小时；获取/解码失败仅做 30 秒短路，不缓存上次的坏值。
 * 错误信息不包含原始响应或解码后的令牌。
 */
internal class CurseForgeTokenSource(
    private val fetchRaw: suspend () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMillis: Long = CURSEFORGE_PUBLIC_TOKEN_TTL_MILLIS,
    private val failureBackoffMillis: Long = CURSEFORGE_PUBLIC_TOKEN_FAILURE_BACKOFF_MILLIS,
) {
    private val mutex = Mutex()
    private var cachedToken: String? = null
    private var cachedAt: Long = 0L
    private var lastFailure: String? = null
    private var lastFailureAt: Long = 0L

    suspend fun token(): String = mutex.withLock {
        val now = clock()
        cachedToken?.let { cached ->
            if (now >= cachedAt && now - cachedAt < ttlMillis) return@withLock cached
        }
        lastFailure?.let { message ->
            if (now >= lastFailureAt && now - lastFailureAt < failureBackoffMillis) throw IllegalStateException(message)
        }
        val raw = try {
            fetchRaw()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val reason = (error as? CurseForgeTokenFetchException)?.message ?: "MSLAPI 令牌服务暂不可用，请稍后重试"
            throw rememberFailure("CurseForge 公共令牌获取失败：$reason", now)
        }
        val decoded = decodeCurseForgePublicToken(raw)
            ?: throw rememberFailure("CurseForge 公共令牌无效（解码失败或为空），请稍后重试", now)
        cachedToken = decoded
        cachedAt = now
        lastFailure = null
        lastFailureAt = 0L
        decoded
    }

    suspend fun invalidate(used: String? = null) {
        mutex.withLock {
            if (used == null || cachedToken == used) {
                cachedToken = null
                cachedAt = 0L
            }
        }
    }

    private fun rememberFailure(message: String, now: Long): IllegalStateException {
        lastFailure = message
        lastFailureAt = now
        return IllegalStateException(message)
    }
}

/** 调用 MSLAPI 获取 CurseForge 公共令牌（Base64 原文）；异常信息只描述原因，不回显响应体。 */
internal suspend fun fetchCurseForgePublicToken(mslApi: MslServerCoreApi): String {
    val response = try {
        mslApi.curseForgeToken()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        throw CurseForgeTokenFetchException("MSLAPI 令牌服务暂不可用，请检查网络后重试")
    }
    if (response.code != 200) {
        throw CurseForgeTokenFetchException("MSLAPI 令牌服务返回错误（code=${response.code}）")
    }
    return response.data?.takeIf(String::isNotBlank)
        ?: throw CurseForgeTokenFetchException("MSLAPI 未返回公共令牌")
}

@OptIn(ExperimentalEncodingApi::class)
internal fun decodeCurseForgePublicToken(raw: String?): String? {
    val compact = raw?.filterNot(Char::isWhitespace)?.takeIf(String::isNotEmpty) ?: return null
    val padded = compact + "=".repeat((4 - compact.length % 4) % 4)
    val bytes = runCatching { Base64.Default.decode(padded) }.getOrNull() ?: return null
    return bytes.toString(Charsets.UTF_8).trim().takeIf(String::isNotEmpty)
}
