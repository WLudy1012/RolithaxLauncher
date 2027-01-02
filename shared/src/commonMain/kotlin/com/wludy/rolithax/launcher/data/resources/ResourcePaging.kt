package com.wludy.rolithax.launcher.data.resources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

private const val SOURCE_TIMEOUT_MS = 45_000L

data class ResourceBatch(val projects: List<ResourceProject>, val fetched: Int, val total: Int)

data class ResourceResults(
    val projects: List<ResourceProject>,
    val nextOffsets: Map<String, Int>,
    val unavailable: List<String> = emptyList(),
)

fun resourceMergeKey(provider: String?, id: String, slug: String?, name: String): String {
    val key = slug?.trim()?.lowercase().orEmpty()
    if (key.isNotEmpty()) return "slug:$key"
    val normalized = name.lowercase().filter(Char::isLetterOrDigit)
    return if (normalized.isNotEmpty()) "name:$normalized" else "id:$provider:$id"
}

fun ResourceProject.mergeKey(): String = resourceMergeKey(providerId, id, slug, name)

class ResourceIndex {
    private val identities = mutableSetOf<String>()
    private val aliases = mutableSetOf<String>()

    fun add(project: ResourceProject): Boolean = add(project.providerId, project.id, project.slug, project.name)

    fun add(provider: String?, id: String, slug: String?, name: String): Boolean {
        val key = resourceMergeKey(provider, id, slug, name)
        if (key in aliases || !identities.add("$provider:$id")) return false
        aliases.add(key)
        return true
    }
}

fun searchTotal(total: Int?, offset: Int, count: Int, requested: Int): Int =
    total?.takeIf { it > 0 } ?: (offset + count + if (count >= requested && count > 0) 1 else 0)

suspend fun mergeResourcePages(
    sources: List<String>,
    offsets: Map<String, Int>?,
    failure: (Boolean, String, Throwable) -> Throwable,
    load: suspend (String, Int) -> ResourceBatch,
): ResourceResults {
    val active = sources.distinct().filter { offsets == null || it in offsets }
    val results = coroutineScope {
        active.map { source ->
            async {
                val offset = offsets?.get(source) ?: 0
                require(offset >= 0)
                try {
                    val batch = withTimeoutOrNull(SOURCE_TIMEOUT_MS) { load(source, offset) }
                        ?: error("请求超时，请重试")
                    Result.success(batch)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
        }.awaitAll()
    }
    val next = mutableMapOf<String, Int>()
    val errors = mutableMapOf<String, Throwable>()
    val pages = results.mapIndexedNotNull { i, result ->
        val source = active[i]
        val offset = offsets?.get(source) ?: 0
        result.fold({ page ->
            val after = offset.toLong() + page.fetched
            if (page.fetched > 0 && after < page.total) next[source] = after.toInt()
            page.projects
        }, { error ->
            errors[source] = error
            next[source] = offset
            null
        })
    }
    val seen = ResourceIndex()
    val merged = buildList {
        for (index in 0 until (pages.maxOfOrNull { it.size } ?: 0)) {
            for (page in pages) {
                val project = page.getOrNull(index) ?: continue
                if (seen.add(project)) add(project)
            }
        }
    }
    if (merged.isEmpty() && errors.isNotEmpty() && next.keys.all { it in errors }) {
        val details = errors.entries.joinToString("；") { (id, error) ->
            val label = when (id) {
                "modrinth" -> "Modrinth"
                "curseforge" -> "CurseForge"
                else -> id
            }
            "${label}：${error.message?.takeIf(String::isNotBlank) ?: "请求失败"}"
        }
        throw failure(errors.size == active.size, details, errors.values.first())
    }
    return ResourceResults(merged, next, errors.keys.toList())
}
