package com.openxcloud.api

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class UpdateTest {

    private fun release(tag: String, prerelease: Boolean) = AppRelease(
        tag = tag,
        version = tag.removePrefix("v"),
        notes = "",
        apkUrl = "https://example.test/$tag.apk",
        apkSize = 1,
        prerelease = prerelease,
    )

    private val published = listOf(
        release("v0.8.0-beta.2", true),
        release("v0.8.0-beta.10", true),
        release("v0.7.0", false),
        release("v0.6.9-beta.1", true),
    )

    @Test
    fun stableChannelIgnoresPrereleases() {
        assertEquals("v0.7.0", UpdateClient().stable(published)?.tag)
    }

    @Test
    fun stableChannelChoosesNewestStableEvenWhenApiOrderChanges() {
        val releases = listOf(
            release("v0.7.0", false),
            release("v0.10.0", false),
            release("v0.9.0", false),
        )
        assertEquals("v0.10.0", UpdateClient().stable(releases)?.tag)
    }

    @Test
    fun betaChannelTakesTheNewestBuildOfAnyKind() {
        assertEquals("v0.8.0-beta.10", UpdateClient().beta(published)?.tag)
    }

    @Test
    fun aLaterBetaNumberIsANewerBuild() {
        assertTrue(isNewer("v0.14.0-beta.6", "0.14.0-beta.5"))
        assertFalse(isNewer("v0.14.0-beta.4", "0.14.0-beta.5"))
        assertFalse(sameVersion("v0.14.0-beta.4", "0.14.0-beta.5"))
        assertTrue(sameVersion("v0.14.0-beta.5", "0.14.0-beta.5"))
    }

    @Test
    fun aBetaIsNotNewerThanTheReleaseOfTheSameNumber() {
        assertFalse(isNewer("0.8.0-beta", "0.8.0"))
        assertTrue(isNewer("0.8.0", "0.8.0-beta"))
    }

    @Test
    fun aChannelOffersAnyDifferentBuildSoBothDirectionsWork() {
        assertTrue(sameVersion("v0.10.3", "0.10.3"))
        assertFalse(sameVersion("v0.10.3-beta", "0.10.3"))
        assertFalse(sameVersion("v0.9.1", "0.10.3"))
        assertFalse(sameVersion("v0.10.4-beta", "0.10.3"))
    }

    @Test
    fun aNewerBetaAndANewerStableBothCountAsUpdates() {
        // What the ticker alert depends on: either channel being ahead of what is installed.
        assertTrue(isNewer("v0.15.3-beta.1", "0.15.2-beta.2"))
        assertTrue(isNewer("v0.15.2", "0.15.2-beta.2"))
        assertFalse(isNewer("v0.15.2-beta.2", "0.15.2-beta.2"))
    }

    @Test
    fun dottedNumbersCompareAsNumbers() {
        assertTrue(isNewer("v0.10.0", "0.9.9"))
        assertFalse(isNewer("v0.7.0", "0.8.0-beta"))
        assertTrue(isNewer("v0.7.1", "0.7.0"))
        assertFalse(isNewer("v0.7.0", "0.7.0"))
    }

    @Test
    fun buildMetadataDoesNotTurnTheSameReleaseIntoAnUpdate() {
        assertTrue(sameVersion("v0.15.11-beta.3+arm64", "0.15.11-beta.3"))
        assertFalse(isNewer("v0.15.11-beta.3+arm64", "0.15.11-beta.3"))
    }

    @Test
    fun installRequiresANewerSemanticVersionAndAnAndroidVersionCode() {
        assertTrue(isInstallableUpdate("0.15.11-beta.4", "0.15.11-beta.3", 135, 134))
        assertFalse(isInstallableUpdate("0.15.11-beta.4", "0.15.11-beta.3", 134, 134))
        assertFalse(isInstallableUpdate("0.15.11-beta.3", "0.15.11-beta.3", 135, 134))
    }

    @Test
    fun stableAssetUsesTheUnsignedNameAndIgnoresLegacyCleanInstallAsset() {
        assertEquals(2, apkAssetPriority("open-xCloud-0.15.13.apk", "0.15.13", false))
        assertEquals(0, apkAssetPriority("open-xCloud-0.15.13-clean-install-debug.apk", "0.15.13", false))
    }

    @Test
    fun betaAssetUsesTheDebugSuffix() {
        assertEquals(2, apkAssetPriority("open-xCloud-0.15.13-beta.1-debug.apk", "0.15.13-beta.1", true))
        assertEquals(0, apkAssetPriority("open-xCloud-0.15.13-beta.1-clean-install-debug.apk", "0.15.13-beta.1", true))
    }

    @Test
    fun releaseFeedParsesAndroidTagsAndIgnoresLinuxOnlyReleases() {
        val feed = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>tag:github.com,2008:Repository/1/v0.15.13</id>
                <title>open-xCloud 0.15.13</title>
                <link rel="alternate" type="text/html" href="https://github.com/DarkevilPT/open-xCloud/releases/tag/v0.15.13"/>
              </entry>
              <entry>
                <id>tag:github.com,2008:Repository/1/v0.15.14-beta.1</id>
                <title>open-xCloud 0.15.14 beta 1</title>
                <link rel="alternate" type="text/html" href="https://github.com/DarkevilPT/open-xCloud/releases/tag/v0.15.14-beta.1"/>
              </entry>
              <entry>
                <id>tag:github.com,2008:Repository/1/v0.15.12-linux-beta.2</id>
                <title>Linux-only</title>
                <link rel="alternate" type="text/html" href="https://github.com/DarkevilPT/open-xCloud/releases/tag/v0.15.12-linux-beta.2"/>
              </entry>
              <entry>
                <id>tag:github.com,2008:Repository/1/v0.15.15</id>
                <title>External URL is ignored</title>
                <link rel="alternate" type="text/html" href="https://example.com/DarkevilPT/open-xCloud/releases/tag/v0.15.15"/>
              </entry>
            </feed>
        """.trimIndent()

        val releases = parseReleaseFeed(feed)

        assertEquals(listOf("v0.15.13", "v0.15.14-beta.1"), releases.map { it.tag })
        assertEquals(listOf(false, true), releases.map { it.prerelease })
    }

    @Test
    fun atomTagsMapToExactChannelAssetsAndPublicReleaseUrls() {
        assertEquals(
            "open-xCloud-0.15.13.apk",
            expectedApkAssetName("0.15.13", prerelease = false),
        )
        assertEquals(
            "open-xCloud-0.15.14-beta.1-debug.apk",
            expectedApkAssetName("0.15.14-beta.1", prerelease = true),
        )
        assertEquals(
            "https://github.com/DarkevilPT/open-xCloud/releases/download/v0.15.13/open-xCloud-0.15.13.apk",
            releaseAssetUrl("v0.15.13", "open-xCloud-0.15.13.apk"),
        )
    }

    @Test
    fun releaseFeedRejectsDoctypeDeclarations() {
        val feed = "<?xml version=\"1.0\"?><!DOCTYPE feed><feed xmlns=\"http://www.w3.org/2005/Atom\"></feed>"
        assertThrows(IllegalArgumentException::class.java) { parseReleaseFeed(feed) }
    }

    @Test
    fun emptyReleaseFeedProducesNoChannels() {
        val feed = """<?xml version="1.0"?><feed xmlns="http://www.w3.org/2005/Atom"></feed>"""
        assertTrue(parseReleaseFeed(feed).isEmpty())
    }

    @Test
    fun releaseWithoutSha256SidecarIsStillDiscoverable() = runBlocking {
        val feed = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>tag:github.com,2008:Repository/1/v0.15.24</id>
                <title>open-xCloud 0.15.24</title>
                <link rel="alternate" type="text/html" href="https://github.com/DarkevilPT/open-xCloud/releases/tag/v0.15.24"/>
              </entry>
            </feed>
        """.trimIndent()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val url = request.url.toString()
            when {
                url == "https://github.com/DarkevilPT/open-xCloud/releases.atom" ->
                    Response.Builder()
                        .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(feed.toResponseBody("application/atom+xml".toMediaType()))
                        .build()
                url == "https://github.com/DarkevilPT/open-xCloud/releases/download/v0.15.24/open-xCloud-0.15.24.apk" ->
                    Response.Builder()
                        .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .header("Content-Length", "12345")
                        .body(ByteArray(0).toResponseBody())
                        .build()
                else ->
                    Response.Builder()
                        .request(request).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                        .body("".toResponseBody())
                        .build()
            }
        }.build()

        val releases = UpdateClient(client).releases()

        assertEquals(listOf("v0.15.24"), releases.map { it.tag })
        assertFalse(releases.single().prerelease)
        assertEquals(12345L, releases.single().apkSize)
        assertNull(releases.single().sha256)
    }

    @Test
    fun releaseFeedCarriesCleanSingleLineChangelogFromContent() {
        val feed = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>tag:github.com,2008:Repository/1/v0.15.28</id>
                <title>open-xCloud 0.15.28</title>
                <link rel="alternate" type="text/html" href="https://github.com/DarkevilPT/open-xCloud/releases/tag/v0.15.28"/>
                <content type="html">&lt;h2&gt;✨ Neon Theme &amp;amp; falling stars&lt;/h2&gt;&lt;ul&gt;&lt;li&gt;&lt;strong&gt;Renamed theme:&lt;/strong&gt; &lt;code&gt;OpenGamepadUI&lt;/code&gt; is now &lt;strong&gt;Neon Theme&lt;/strong&gt;.&lt;/li&gt;&lt;li&gt;&lt;strong&gt;December snowfall:&lt;/strong&gt; switches back in December.&lt;/li&gt;&lt;/ul&gt;&lt;h2&gt;📥 Install&lt;/h2&gt;&lt;ul&gt;&lt;li&gt;Android: &lt;code&gt;open-xCloud-0.15.28.apk&lt;/code&gt;&lt;/li&gt;&lt;/ul&gt;</content>
              </entry>
            </feed>
        """.trimIndent()

        val releases = parseReleaseFeed(feed)

        assertEquals(
            "✨ Neon Theme & falling stars • Renamed theme: OpenGamepadUI is now Neon Theme. • December snowfall: switches back in December.",
            releases.single().changelog,
        )
        assertFalse(releases.single().changelog.contains("Install"))
        assertFalse(releases.single().changelog.contains('\n'))
    }

    @Test
    fun cleanReleaseChangelogHandlesMarkdownEntitiesAndTruncates() {
        val markdown = """
            ## ✨ Neon Theme & falling stars

            - **Renamed theme:** `OpenGamepadUI` is now **Neon Theme** — it&#39;s automatic.
            - **Snow:** December's snowfall &amp; stars.

            ## 📥 Install

            - Android: `open-xCloud-0.15.28.apk`
        """.trimIndent()

        val line = cleanReleaseChangelog(markdown)

        assertEquals(
            "✨ Neon Theme & falling stars • Renamed theme: OpenGamepadUI is now Neon Theme — it's automatic. • Snow: December's snowfall & stars.",
            line,
        )
        assertTrue(cleanReleaseChangelog("## Title\n\n- " + "word ".repeat(200), maxChars = 80).endsWith("…"))
    }

    @Test
    fun changelogsParseAndPickTheAppLanguageWithFallbacks() {
        val json = """
            {
              "v0.15.29-beta.1": {
                "en": "Ticker scrolls the changelog.",
                "pt-BR": "A linha do ticker rola o changelog.",
                "es-ES": "La línea del ticker muestra el changelog."
              },
              "v0.15.28": { "en": "Neon Theme." }
            }
        """.trimIndent()

        val changelogs = parseChangelogs(json)

        assertEquals("A linha do ticker rola o changelog.", localizedChangelog("v0.15.29-beta.1", "pt-BR", changelogs))
        assertEquals("A linha do ticker rola o changelog.", localizedChangelog("0.15.29-beta.1", "pt-PT", changelogs))
        assertEquals("La línea del ticker muestra el changelog.", localizedChangelog("v0.15.29-beta.1", "es-MX", changelogs))
        assertEquals("Ticker scrolls the changelog.", localizedChangelog("v0.15.29-beta.1", "ja", changelogs))
        assertNull(localizedChangelog("v0.15.27", "pt-BR", changelogs))
        assertTrue(parseChangelogs("not json").isEmpty())
    }

    @Test
    fun changelogsFetchHandlesMissingFileAndParsesPublishedTranslations() = runBlocking {
        fun clientReturning(code: Int, body: String): OkHttpClient =
            OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message(if (code == 200) "OK" else "Not Found")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build()

        assertNull(UpdateClient(clientReturning(404, "")).changelogsJson())

        val json = """{"v0.15.29-beta.1":{"pt-BR":"A linha do ticker rola o changelog."}}"""
        val raw = UpdateClient(clientReturning(200, json)).changelogsJson()
        assertEquals(
            "A linha do ticker rola o changelog.",
            localizedChangelog("v0.15.29-beta.1", "pt-BR", parseChangelogs(raw.orEmpty())),
        )
    }

    @Test
    fun sha256SidecarParserAcceptsStandardChecksumFilesAndRejectsInvalidValues() {
        val digest = "a".repeat(64)
        assertEquals(digest, parseSha256("$digest  open-xCloud.apk"))
        assertEquals(digest, parseSha256(digest.uppercase()))
        assertNull(parseSha256("not a checksum"))
        assertNull(parseSha256("${digest}z"))
    }
}
