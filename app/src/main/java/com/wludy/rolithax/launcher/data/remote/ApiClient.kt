package com.wludy.rolithax.launcher.data.remote

import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import com.wludy.rolithax.launcher.BuildConfig
import com.wludy.rolithax.launcher.data.AppLogger
import com.wludy.rolithax.launcher.shared.MslApiRateLimiter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.concurrent.TimeUnit

object ApiClient {

    data class DaemonConnection(
        val api: DaemonApi,
        val client: OkHttpClient,
    )

    /**
     * 客户端 User-Agent：直接读 BuildConfig.VERSION_NAME，
     * 发版时不再需要手工同步版本号。
     */
    internal val USER_AGENT = "Rolithax-Launcher/${BuildConfig.VERSION_NAME}"

    fun build(baseUrl: String, apiKey: String): DaemonApi {
        return buildDaemonConnection(baseUrl, apiKey).api
    }

    fun buildDaemonConnection(
        baseUrl: String,
        apiKey: String,
        trustedCertificates: Map<String, String> = emptyMap(),
    ): DaemonConnection {
        val builder = OkHttpClient.Builder()
            .addInterceptor(httpLoggingInterceptor())
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("User-Agent", USER_AGENT)
                    .apply { if (apiKey.isNotBlank()) header("x-api-key", apiKey) }
                    .build()
                chain.proceed(request)
            }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)

        DaemonTls.configure(builder, baseUrl, trustedCertificates)
        val client = builder.build()

        val api = Retrofit.Builder()
            .baseUrl(ensureTrailingSlash(baseUrl))
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(DaemonApi::class.java)
        return DaemonConnection(api, client)
    }

    private fun httpLoggingInterceptor(): okhttp3.Interceptor = okhttp3.Interceptor { chain ->
        val request = chain.request()
        val url = request.url
        val safeUrl = "${url.scheme}://${url.host}:${url.port}"
        val started = System.nanoTime()
        try {
            val response = chain.proceed(request)
            val cost = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            AppLogger.d("HTTP", "${request.method} $safeUrl -> ${response.code} (${cost}ms)")
            response
        } catch (e: Exception) {
            AppLogger.w("HTTP", "请求失败 ${request.method} $safeUrl ${e.javaClass.simpleName}")
            throw e
        }
    }

    /** 构建 MSLX 官方在线 API 客户端(无需认证)。 */
    private fun buildMslJavaApiUncached(): MslJavaApi {
        val client = OkHttpClient.Builder()
            .addInterceptor(httpLoggingInterceptor())
            .addInterceptor { chain ->
                awaitMslApiSlot(chain)
                chain.proceed(chain.request())
            }
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .addHeader("User-Agent", USER_AGENT)
                    .build()
                chain.proceed(request)
            }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl("https://api.mslmc.cn/v3/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MslJavaApi::class.java)
    }

    /** 构建 MSLAPI v4 服务端核心接口客户端(无需认证)。 */
    private fun buildMslServerCoreApiUncached(): MslServerCoreApi {
        val client = OkHttpClient.Builder()
            .addInterceptor(httpLoggingInterceptor())
            .addInterceptor { chain ->
                awaitMslApiSlot(chain)
                chain.proceed(chain.request())
            }
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .addHeader("User-Agent", USER_AGENT)
                    .build()
                chain.proceed(request)
            }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl("https://api.mslmc.cn/v4/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MslServerCoreApi::class.java)
    }

    /** 构建 Microsoft OpenJDK GitHub API 客户端(无需认证)。 */
    private fun buildMicrosoftJavaApiUncached(): MicrosoftJavaApi {
        val client = OkHttpClient.Builder()
            .addInterceptor(httpLoggingInterceptor())
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .addHeader("Accept", "application/vnd.github+json")
                    .addHeader("User-Agent", USER_AGENT)
                    .build()
                chain.proceed(request)
            }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl("https://api.github.com/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MicrosoftJavaApi::class.java)
    }

    /** 构建 GitHub Releases API 客户端(公开仓库，无需认证)。 */
    private fun buildGitHubReleaseApiUncached(): GitHubReleaseApi {
        val client = OkHttpClient.Builder()
            .addInterceptor(httpLoggingInterceptor())
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .addHeader("Accept", "application/vnd.github+json")
                    .addHeader("User-Agent", USER_AGENT)
                    .build()
                chain.proceed(request)
            }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl("https://api.github.com/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(GitHubReleaseApi::class.java)
    }

    /** 构建一言（Hitokoto）金句 API 客户端（公开接口，无需认证）。 */
    private fun buildHitokotoApiUncached(): HitokotoApi {
        val client = OkHttpClient.Builder()
            .addInterceptor(httpLoggingInterceptor())
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .addHeader("Accept", "application/json")
                    .addHeader("User-Agent", USER_AGENT)
                    .build()
                chain.proceed(request)
            }
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl("https://v1.hitokoto.cn/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(HitokotoApi::class.java)
    }

    private val mslJavaApi by lazy { buildMslJavaApiUncached() }
    private val mslServerCoreApi by lazy { buildMslServerCoreApiUncached() }
    private val microsoftJavaApi by lazy { buildMicrosoftJavaApiUncached() }
    private val githubReleaseApi by lazy { buildGitHubReleaseApiUncached() }
    private val hitokotoApi by lazy { buildHitokotoApiUncached() }

    fun buildMslJavaApi(): MslJavaApi = mslJavaApi
    fun buildMslServerCoreApi(): MslServerCoreApi = mslServerCoreApi
    fun buildMicrosoftJavaApi(): MicrosoftJavaApi = microsoftJavaApi
    fun buildGitHubReleaseApi(): GitHubReleaseApi = githubReleaseApi
    fun buildHitokotoApi(): HitokotoApi = hitokotoApi

    /**
     * 构建第三方服务器状态查询客户端（mcsrvstat.us / mcstatus.io，公开接口无需认证）。
     *
     * 公开 API 客户端始终使用系统证书校验。
     */
    private fun <T> buildServerStatusApi(baseUrl: String, service: Class<T>): T {
        val client = OkHttpClient.Builder()
            .addInterceptor(httpLoggingInterceptor())
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .addHeader("Accept", "application/json")
                    .addHeader("User-Agent", USER_AGENT)
                    .build()
                chain.proceed(request)
            }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(service)
    }

    /** 第三方服务器状态 API：mcsrvstat.us（图标来源首选）。 */
    private val mcsrvstatApi by lazy { buildServerStatusApi("https://api.mcsrvstat.us/", McsrvstatApi::class.java) }
    private val mcstatusApi by lazy { buildServerStatusApi("https://api.mcstatus.io/", McstatusApi::class.java) }

    fun buildMcsrvstatApi(): McsrvstatApi = mcsrvstatApi

    /** 第三方服务器状态 API：mcstatus.io（mcsrvstat.us 无结果时回退）。 */
    fun buildMcstatusApi(): McstatusApi = mcstatusApi

    /**
     * 规范化 Daemon 地址：
     * - trim + trimEnd('/')；
     * - 无协议前缀（忽略大小写）时补 https://；
     * - allowHttp=false（默认，安全）：明文 http:// 自动升级为 https://；
     * - allowHttp=true（用户勾选并确认后）：保留用户输入的 http:// 明文地址，
     *   仅用于完全可信的内网场景（明文传输有被窃听/篡改风险）。
     */
    fun normalizeDaemonUrl(input: String, allowHttp: Boolean = false): String {
        var url = input.trim().trimEnd('/')
        if (url.isNotBlank() && !url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            url = "https://$url"
        }
        if (!allowHttp && url.startsWith("http://", ignoreCase = true)) {
            url = "https://" + url.substringAfter("://", url)
        }
        return url
    }

    /**
     * 尽力从请求异常中提取 Daemon 统一响应体的 message 文案。
     *
     * Retrofit 对 HTTP 非 2xx 抛 HttpException，业务 message 在 errorBody 里
     * （插件端点以 HTTP 状态码承载业务码，如 410 配对码过期）；提取失败返回 null，
     * 由调用方回退到异常自身文案。
     */
    fun errorMessageFrom(throwable: Throwable): String? {
        val http = generateSequence(throwable) { it.cause }
            .filterIsInstance<retrofit2.HttpException>()
            .firstOrNull()
            ?: return null
        val body = runCatching { http.response()?.errorBody()?.string() }.getOrNull()
        if (body.isNullOrBlank()) return null
        val message = runCatching {
            com.google.gson.Gson().fromJson(body, com.wludy.rolithax.launcher.data.model.ApiResponse::class.java)?.message
        }.getOrNull()
        return message?.takeIf { it.isNotBlank() }
    }

    private fun ensureTrailingSlash(url: String): String =
        if (url.endsWith("/")) url else "$url/"

    /** 共用的 Gson 实例（Retrofit 转换器之外的手动解析，如 CNB 标签页内嵌数据）。 */
    internal fun gson(): com.google.gson.Gson = sharedGson

    private val sharedGson by lazy { com.google.gson.Gson() }
}

private fun awaitMslApiSlot(chain: okhttp3.Interceptor.Chain) {
    try {
        runBlocking {
            if (chain.call().isCanceled()) throw IOException("Canceled")
            val cancellationWatcher = launch {
                while (isActive) {
                    if (chain.call().isCanceled()) {
                        this@runBlocking.cancel()
                        break
                    }
                    delay(25)
                }
            }
            try {
                MslApiRateLimiter.awaitSlot()
            } finally {
                cancellationWatcher.cancel()
            }
            if (chain.call().isCanceled()) throw IOException("Canceled")
        }
    } catch (e: CancellationException) {
        if (chain.call().isCanceled()) throw IOException("Canceled", e)
        throw e
    }
}
