package com.openxcloud.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
}
