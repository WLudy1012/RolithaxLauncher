package com.wludy.rolithax.launcher.data.resources

import android.content.Context
import com.google.gson.JsonObject
import com.wludy.rolithax.launcher.BuildConfig
import okhttp3.Cache
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query

interface ModrinthApi {
    @GET("search")
    suspend fun search(
        @Query("query") query: String,
        @Query("limit") limit: Int,
        @Query("offset") offset: Int,
        @Query("facets") facets: String?,
        @Header("If-None-Match") etag: String?,
    ): Response<JsonObject>

    @GET("project/{id}/version")
    suspend fun versions(
        @Path("id") id: String,
        @Query("loader_fields") loaderFields: String?,
        @Query("loaders") loaders: String?,
        @Query("include_changelog") includeChangelog: Boolean = false,
    ): Response<List<JsonObject>>

    @GET("project/{id}")
    suspend fun project(@Path("id") id: String): Response<JsonObject>

    @GET("version/{id}")
    suspend fun version(@Path("id") id: String): Response<JsonObject>
}

object ModrinthApiFactory {
    fun create(context: Context): ModrinthApi = build(context, "https://api.modrinth.com/v3/", "http/modrinth-v3")

    /** MCIM 镜像沿用 Modrinth v2 路径；字段较旧，解析器向下兼容。 */
    fun createMirror(context: Context): ModrinthApi = build(context, "https://mod.mcimirror.top/modrinth/v2/", "http/modrinth-mirror")

    private fun build(context: Context, baseUrl: String, cacheName: String): ModrinthApi {
        val cacheDir = java.io.File(context.cacheDir, cacheName).apply { mkdirs() }
        val client = OkHttpClient.Builder()
            .cache(Cache(cacheDir, 32L * 1024 * 1024))
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("User-Agent", "Rolithax-Launcher/${BuildConfig.VERSION_NAME} (https://github.com/WLudy1012/RolithaxLauncher)")
                        .header("Accept", "application/json")
                        .build(),
                )
            }
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ModrinthApi::class.java)
    }
}
