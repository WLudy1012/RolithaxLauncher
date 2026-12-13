package com.wludy.rolithax.launcher.data

import com.wludy.rolithax.launcher.data.remote.GitHubRelease
import com.wludy.rolithax.launcher.data.remote.GitHubReleaseAsset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRepositoryFallbackTest {

    /** GitHub 构建的摘要。 */
    private val githubDigest = "539ac5268fd189817c3dbfa19d1672ec56b103db5e66785c61600e4930406454"

    /** CNB 另一次构建的摘要：同名资产字节与 GitHub 不同。 */
    private val cnbDigest = "ea43f910b48ee6e40587dbf225b9285447f014eb23ae34e109bfe4c86f1a382e"

    private val liteGithubDigest = "5e0fce4f19fcba8eec32051010ab5622f7e9481f2de4b42af8cda7094c0eb179"
    private val liteCnbDigest = "a258a7a30109de4dae7a0b9b368a7b4c6f28186dd3a49ff881fdadf8b43ed07d"

    private fun release(
        tag: String,
        full: Pair<String, Long>? = "app-release.apk" to 50_058_089L,
        lite: Pair<String, Long>? = "app-release-lite.apk" to 11_991_596L,
        body: String = "release notes",
        prerelease: Boolean = false,
        digest: String = githubDigest,
        liteDigest: String = liteGithubDigest,
        baseUrl: String = "https://github.com/WLudy1012/RolithaxLauncher/releases/download/$tag",
    ): GitHubRelease {
        val assets = buildList {
            if (full != null) add(
                GitHubReleaseAsset(
                    name = full.first,
                    browserDownloadUrl = "$baseUrl/${full.first}",
                    size = full.second,
                    digest = "sha256:$digest",
                )
            )
            if (lite != null) add(
                GitHubReleaseAsset(
                    name = lite.first,
                    browserDownloadUrl = "$baseUrl/${lite.first}",
                    size = lite.second,
                    digest = "sha256:$liteDigest",
                )
            )
        }
        return GitHubRelease(
            tagName = tag,
            name = tag,
            body = body,
            prerelease = prerelease,
            publishedAt = "2026-10-18T05:41:07Z",
            assets = assets,
        )
    }

    private fun repository(
        github: suspend () -> List<GitHubRelease>,
        tags: suspend () -> List<String>,
        releasePage: suspend (String) -> GitHubRelease?,
    ) = UpdateRepository(githubReleases = github, cnbTags = tags, cnbRelease = releasePage)

    @Test
    fun githubFailureFallsBackToCnbMetadata() = runBlocking {
        val repo = repository(
            github = { throw IllegalStateException("network down") },
            tags = { listOf("v1.8.0", "v1.7.12-Beta") },
            releasePage = { tag ->
                if (tag == "v1.8.0") {
                    release(
                        "v1.8.0",
                        digest = cnbDigest,
                        liteDigest = liteCnbDigest,
                        baseUrl = "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/v1.8.0",
                    )
                } else {
                    null
                }
            },
        )

        val update = requireNotNull(repo.checkLatest("1.7.12", UpdateChannel.STABLE).getOrThrow())

        assertEquals("1.8.0", update.version)
        assertFalse(update.beta)
        assertEquals(50_058_089L, update.apkSize)
        assertEquals(cnbDigest, update.sha256)
        // CNB 路径元数据与制品同源：镜像摘要就是本次解析出的摘要
        assertEquals(cnbDigest, update.cnbSha256)
        assertTrue(update.embeddedJre)
        assertEquals(
            "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/v1.8.0/app-release.apk",
            update.downloadUrl,
        )
        assertEquals(
            "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/v1.8.0/app-release.apk",
            update.cnbUrl,
        )
        assertEquals("app-release-lite.apk", update.liteUrl?.substringAfterLast('/'))
        assertEquals(liteCnbDigest, update.liteSha256)
        assertTrue(update.hasLiteVariant)
    }

    @Test
    fun githubMetadataUsesCnbHashForTheCnbMirror() = runBlocking {
        val repo = repository(
            github = { listOf(release("v1.8.0", digest = githubDigest)) },
            tags = { error("GitHub 元数据可用时不应列出 CNB tag") },
            releasePage = { tag ->
                require(tag == "v1.8.0")
                // CNB 镜像构建的字节与 GitHub 不同：摘要必须来自 CNB 自己的发布记录
                release("v1.8.0", digest = cnbDigest, baseUrl = "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/v1.8.0")
            },
        )

        val update = requireNotNull(repo.checkLatest("1.7.12", UpdateChannel.STABLE).getOrThrow())

        assertEquals(githubDigest, update.sha256)
        assertEquals(cnbDigest, update.cnbSha256)
        assertTrue(update.cnbSha256 != update.sha256)
        assertEquals(
            "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/v1.8.0/app-release.apk",
            update.cnbUrl,
        )
    }

    @Test
    fun githubMetadataWithoutCnbHashDisablesMirror() = runBlocking {
        val repo = repository(
            github = { listOf(release("v1.8.0", digest = githubDigest)) },
            tags = { error("不应列出 CNB tag") },
            releasePage = { throw IllegalStateException("CNB 不可达") },
        )

        val update = requireNotNull(repo.checkLatest("1.7.12", UpdateChannel.STABLE).getOrThrow())

        // 查不到 CNB 自己的摘要时不能使用镜像，否则会拿 GitHub 摘要校验 CNB 文件而必然失败
        assertNull(update.cnbUrl)
        assertNull(update.cnbSha256)
        assertNull(update.liteCnbUrl)
        assertNull(update.liteCnbSha256)
        assertEquals(githubDigest, update.sha256)
    }

    @Test
    fun githubMetadataWithoutCnbAssetDisablesMirror() = runBlocking {
        val repo = repository(
            github = { listOf(release("v1.8.0", digest = githubDigest)) },
            tags = { error("不应列出 CNB tag") },
            releasePage = { release("v1.8.0", digest = cnbDigest, full = "other.apk" to 1_000L, lite = null) },
        )

        val update = requireNotNull(repo.checkLatest("1.7.12", UpdateChannel.STABLE).getOrThrow())

        assertNull(update.cnbUrl)
        assertNull(update.cnbSha256)
    }

    @Test
    fun unifiedApkUsesExactChecksumRowAndDisablesLegacyVariants() = runBlocking {
        val githubUrl = "https://github.com/WLudy1012/RolithaxLauncher/releases/download/v1.9.0/RolithaxLauncher.apk"
        val published = release(
            tag = "v1.9.0",
            body = """
                下载 `RolithaxLauncher.apk` 安装。
                | `old-RolithaxLauncher.apk` | `$liteGithubDigest` |
                | `RolithaxLauncher.apk` | `$githubDigest` |
            """.trimIndent(),
        )
        val repo = repository(
            github = {
                listOf(
                    published.copy(
                        assets = published.assets + GitHubReleaseAsset(
                            name = "RolithaxLauncher.apk",
                            browserDownloadUrl = githubUrl,
                            size = 14_648_206L,
                        )
                    )
                )
            },
            tags = { error("不应列出 CNB tag") },
            releasePage = { release("v1.9.0", full = "RolithaxLauncher.apk" to 14_648_206L, lite = null, digest = cnbDigest) },
        )

        val update = requireNotNull(repo.checkLatest("1.8.2", UpdateChannel.STABLE).getOrThrow())
        assertEquals("RolithaxLauncher.apk", update.apkName)
        assertEquals(githubUrl, update.downloadUrl)
        assertEquals(
            "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/v1.9.0/RolithaxLauncher.apk",
            update.cnbUrl,
        )
        assertEquals(cnbDigest, update.cnbSha256)
        assertEquals(githubDigest, update.sha256)
        // 统一包约 15MB，不含 JRE
        assertFalse(update.embeddedJre)
        assertFalse(update.hasLiteVariant)
    }

    @Test
    fun largeUnifiedApkIsStillDetectedAsEmbeddedJre() = runBlocking {
        val repo = repository(
            github = {
                listOf(
                    release(
                        tag = "v1.9.0",
                        full = "RolithaxLauncher.apk" to 60_000_000L,
                        lite = null,
                    )
                )
            },
            tags = { error("不应列出 CNB tag") },
            releasePage = { null },
        )

        val update = requireNotNull(repo.checkLatest("1.8.2", UpdateChannel.STABLE).getOrThrow())
        // 体积判定不按文件名排除：统一包重新内嵌 JRE 时应显示「内置 JRE」
        assertTrue(update.embeddedJre)
    }

    @Test
    fun cnbCanServeUnifiedAndHistoricalLiteOnlyApks() = runBlocking {
        val repo = repository(
            github = { error("网络不可用") },
            tags = { listOf("v1.9.0-Beta", "v1.8.3") },
            releasePage = { tag ->
                when (tag) {
                    "v1.9.0-Beta" -> release(
                        tag,
                        full = "RolithaxLauncher.apk" to 13_000_000L,
                        lite = null,
                        digest = cnbDigest,
                        baseUrl = "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/$tag",
                    )
                    else -> release(
                        tag,
                        full = null,
                        digest = cnbDigest,
                        liteDigest = liteCnbDigest,
                        baseUrl = "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/$tag",
                    )
                }
            },
        )

        val stable = requireNotNull(repo.checkLatest("1.8.2", UpdateChannel.STABLE).getOrThrow())
        // 只有精简版资产时它就是主包：没有单独的「精简版变体」，摘要作为主摘要
        assertEquals("app-release-lite.apk", stable.apkName)
        assertEquals(liteCnbDigest, stable.sha256)
        assertEquals(liteCnbDigest, stable.cnbSha256)
        assertFalse(stable.hasLiteVariant)
        val beta = requireNotNull(repo.checkLatest("1.8.2", UpdateChannel.BETA).getOrThrow())
        assertEquals("RolithaxLauncher.apk", beta.apkName)
        assertEquals(cnbDigest, beta.sha256)
        assertEquals(cnbDigest, beta.cnbSha256)
        assertFalse(beta.embeddedJre)
    }

    @Test
    fun githubPrereleaseIsVisibleOnlyToBetaChannel() = runBlocking {
        val repo = repository(
            github = {
                listOf(
                    release(
                        tag = "v1.9.0-Beta",
                        full = "RolithaxLauncher.apk" to 13_000_000L,
                        lite = null,
                        prerelease = true,
                    )
                )
            },
            tags = { error("不应列出 CNB tag") },
            releasePage = { null },
        )

        assertNull(repo.checkLatest("1.8.2", UpdateChannel.STABLE).getOrThrow())
        val beta = requireNotNull(repo.checkLatest("1.8.2", UpdateChannel.BETA).getOrThrow())
        assertEquals("RolithaxLauncher.apk", beta.apkName)
        assertTrue(beta.beta)
    }

    @Test
    fun nonStandardPreReleaseSuffixIsHiddenFromStableChannel() = runBlocking {
        val repo = repository(
            github = { error("网络不可用") },
            tags = { listOf("v1.9.0-rc1") },
            releasePage = { release("v1.9.0-rc1", digest = cnbDigest) },
        )

        assertNull(repo.checkLatest("1.8.2", UpdateChannel.STABLE).getOrThrow())
        val beta = requireNotNull(repo.checkLatest("1.8.2", UpdateChannel.BETA).getOrThrow())
        assertEquals("1.9.0", beta.version)
        assertTrue(beta.beta)
    }

    @Test
    fun cnbPrereleaseFlagHidesVersionFromStableChannel() = runBlocking {
        val repo = repository(
            github = { error("网络不可用") },
            tags = { listOf("v1.9.0") },
            releasePage = { release("v1.9.0", digest = cnbDigest, prerelease = true) },
        )

        assertNull(repo.checkLatest("1.8.2", UpdateChannel.STABLE).getOrThrow())
        val beta = requireNotNull(repo.checkLatest("1.8.2", UpdateChannel.BETA).getOrThrow())
        assertEquals("1.9.0", beta.version)
    }

    @Test
    fun emptyGitHubListMeansNoUpdateWithoutFallback() = runBlocking {
        val repo = repository(
            github = { emptyList() },
            tags = { throw IllegalStateException("CNB 不应被调用") },
            releasePage = { throw IllegalStateException("CNB 不应被调用") },
        )

        assertNull(repo.checkLatest("1.7.12", UpdateChannel.STABLE).getOrThrow())
    }

    @Test
    fun stableChannelSkipsBetaTags() = runBlocking {
        val repo = repository(
            github = { throw IllegalStateException("network down") },
            tags = { listOf("v1.7.13-Beta") },
            releasePage = { release("v1.7.13-Beta", digest = cnbDigest) },
        )

        assertNull(repo.checkLatest("1.7.12", UpdateChannel.STABLE).getOrThrow())

        val beta = requireNotNull(repo.checkLatest("1.7.12", UpdateChannel.BETA).getOrThrow())
        assertEquals("1.7.13", beta.version)
        assertTrue(beta.beta)
    }

    @Test
    fun forceTagAmongCandidatesMarksForceUpdate() = runBlocking {
        val repo = repository(
            github = { throw IllegalStateException("network down") },
            tags = { listOf("v1.8.0", "v1.9.0-Force") },
            releasePage = { tag -> if (tag == "v1.9.0-Force") release(tag, digest = cnbDigest) else null },
        )

        val update = requireNotNull(repo.checkLatest("1.7.12", UpdateChannel.STABLE).getOrThrow())
        assertEquals("1.9.0", update.version)
        assertTrue(update.forceUpdate)
    }

    @Test
    fun legacyForceMarkerInReleaseBodyStillForces() = runBlocking {
        val repo = repository(
            github = { throw IllegalStateException("network down") },
            tags = { listOf("v1.9.0") },
            releasePage = { release("v1.9.0", body = "本次为强制更新，请务必升级", digest = cnbDigest) },
        )

        val update = requireNotNull(repo.checkLatest("1.7.12", UpdateChannel.STABLE).getOrThrow())
        assertTrue(update.forceUpdate)
    }

    @Test
    fun newestTagWithoutApkFallsBackToOlderRelease() = runBlocking {
        val repo = repository(
            github = { throw IllegalStateException("network down") },
            tags = { listOf("v1.9.0", "v1.8.0") },
            releasePage = { tag ->
                when (tag) {
                    "v1.9.0" -> release("v1.9.0", full = null, lite = null, digest = cnbDigest)
                    else -> release("v1.8.0", digest = cnbDigest)
                }
            },
        )

        val update = requireNotNull(repo.checkLatest("1.7.12", UpdateChannel.STABLE).getOrThrow())
        assertEquals("1.8.0", update.version)
    }

    @Test
    fun cnbPageRequestsAreCappedEvenWhenAllPagesFail() = runBlocking {
        var calls = 0
        val repo = repository(
            github = { throw IllegalStateException("network down") },
            tags = { (0..9).map { "v1.9.$it" } },
            releasePage = {
                calls++
                throw IllegalStateException("CNB 503")
            },
        )

        assertTrue(repo.checkLatest("1.8.0", UpdateChannel.STABLE).isFailure)
        // 页面上限按请求次数计算：不能因为每次失败就继续遍历全部历史 tag
        assertEquals(5, calls)
    }

    @Test
    fun cnbPageRequestsAreCappedWhenPagesHaveNoApk() = runBlocking {
        var calls = 0
        val repo = repository(
            github = { throw IllegalStateException("network down") },
            tags = { (0..9).map { "v1.9.$it" } },
            releasePage = { tag ->
                calls++
                release(tag, full = null, lite = null, digest = cnbDigest, baseUrl = "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/$tag")
            },
        )

        assertNull(repo.checkLatest("1.8.0", UpdateChannel.STABLE).getOrThrow())
        assertEquals(5, calls)
    }

    @Test
    fun cnbErrorsFailClosedInsteadOfReportingLatest() = runBlocking {
        val repo = repository(
            github = { throw IllegalStateException("github down") },
            tags = { listOf("v1.9.0", "v1.8.9", "v1.8.8") },
            releasePage = { throw IllegalStateException("CNB 503") },
        )

        // 源不可用必须表现为失败，不能返回 null 让界面提示「已是最新版本」
        assertTrue(repo.checkLatest("1.8.0", UpdateChannel.STABLE).isFailure)
    }

    @Test
    fun notNewerThanCurrentReturnsNull() = runBlocking {
        val repo = repository(
            github = { throw IllegalStateException("network down") },
            tags = { listOf("v1.8.0") },
            releasePage = { release("v1.8.0", digest = cnbDigest) },
        )

        assertNull(repo.checkLatest("1.8.0", UpdateChannel.STABLE).getOrThrow())
        assertNull(repo.checkLatest("1.8.1", UpdateChannel.STABLE).getOrThrow())
    }

    @Test
    fun bothSourcesUnavailableReturnsFailure() = runBlocking {
        val repo = repository(
            github = { throw IllegalStateException("github down") },
            tags = { throw IllegalStateException("cnb down") },
            releasePage = { null },
        )

        assertTrue(repo.checkLatest("1.7.12", UpdateChannel.STABLE).isFailure)
    }

    @Test
    fun cancellationIsNotSwallowedByFallback() = runBlocking {
        val repo = repository(
            github = { throw kotlinx.coroutines.CancellationException("cancelled") },
            tags = { throw IllegalStateException("CNB 不应被调用") },
            releasePage = { throw IllegalStateException("CNB 不应被调用") },
        )

        var thrown: Throwable? = null
        try {
            repo.checkLatest("1.7.12", UpdateChannel.STABLE).getOrThrow()
        } catch (e: kotlinx.coroutines.CancellationException) {
            thrown = e
        }
        assertNotNull(thrown)
    }
}
