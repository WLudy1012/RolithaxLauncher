package com.wludy.rolithax.launcher.data.resources

import com.google.gson.annotations.SerializedName
import com.wludy.rolithax.launcher.data.remote.ApiClient
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import java.util.concurrent.TimeUnit

/** 资源简介的中文翻译；失败时保持上游原文，不阻塞搜索结果。 */
internal interface ResourceTranslator {
    suspend fun translateModrinth(ids: List<String>): Map<String, String> = emptyMap()
    suspend fun translateCurseForge(ids: List<Int>): Map<Int, String> = emptyMap()
}

internal object NoopResourceTranslator : ResourceTranslator

internal class McimResourceTranslator(private val api: McimTranslateApi) : ResourceTranslator {
    override suspend fun translateModrinth(ids: List<String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        return runCatching {
            val response = api.modrinth(ModrinthTranslationRequest(ids.distinct()))
            if (!response.isSuccessful) return@runCatching emptyMap()
            response.body().orEmpty()
                .mapNotNull { item -> item.projectId?.takeIf(String::isNotBlank)?.let { it to item.translated.orEmpty() } }
                .filter { it.second.isNotBlank() }
                .toMap()
        }.getOrDefault(emptyMap())
    }

    override suspend fun translateCurseForge(ids: List<Int>): Map<Int, String> {
        if (ids.isEmpty()) return emptyMap()
        return runCatching {
            val response = api.curseForge(CurseForgeTranslationRequest(ids.distinct()))
            if (!response.isSuccessful) return@runCatching emptyMap()
            response.body().orEmpty()
                .mapNotNull { item -> item.modId?.takeIf { it > 0 }?.let { it to item.translated.orEmpty() } }
                .filter { it.second.isNotBlank() }
                .toMap()
        }.getOrDefault(emptyMap())
    }
}

internal interface McimTranslateApi {
    @POST("translate/modrinth")
    suspend fun modrinth(@Body body: ModrinthTranslationRequest): Response<List<ModrinthTranslationResponse>>

    @POST("translate/curseforge")
    suspend fun curseForge(@Body body: CurseForgeTranslationRequest): Response<List<CurseForgeTranslationResponse>>

    @GET("translate/modrinth/{id}")
    suspend fun modrinthSingle(@Path("id") id: String): Response<ModrinthTranslationResponse>

    @GET("translate/curseforge/{id}")
    suspend fun curseForgeSingle(@Path("id") id: Int): Response<CurseForgeTranslationResponse>
}

internal data class ModrinthTranslationRequest(
    @SerializedName("project_ids") val projectIds: List<String>,
)

internal data class CurseForgeTranslationRequest(
    @SerializedName("modids") val modIds: List<Int>,
)

internal data class ModrinthTranslationResponse(
    @SerializedName("project_id") val projectId: String? = null,
    @SerializedName("translated") val translated: String? = null,
)

internal data class CurseForgeTranslationResponse(
    @SerializedName("modid") val modId: Int? = null,
    @SerializedName("translated") val translated: String? = null,
)

internal object ResourceTranslatorFactory {
    fun create(): ResourceTranslator {
        val client = OkHttpClient.Builder()
            .connectTimeout(2_500, TimeUnit.MILLISECONDS)
            .readTimeout(2_500, TimeUnit.MILLISECONDS)
            .callTimeout(3_000, TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("User-Agent", ApiClient.USER_AGENT)
                        .header("Accept", "application/json")
                        .build(),
                )
            }
            .build()
        val api = Retrofit.Builder()
            .baseUrl("https://mod.mcimirror.top/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(McimTranslateApi::class.java)
        return McimResourceTranslator(api)
    }
}
