package com.openxcloud.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * One published build. GitHub carries two channels: a release without the prerelease flag is the
 * stable build, and the prerelease ones are the debug builds tagged `-beta`.
 */
data class AppRelease(
    val tag: String,
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val prerelease: Boolean,
    /** `sha256:…` for the asset, when GitHub publishes one. */
    val sha256: String? = null,
)

class UpdateClient(private val client: OkHttpClient = OkHttpClient()) {

    suspend fun releases(): List<AppRelease> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://api.github.com/repos/DarkevilPT/open-xCloud/releases?per_page=40")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "open-xCloud-Android")
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("GitHub HTTP ${response.code}")
            val array = JSONArray(body)
            (0 until array.length()).mapNotNull { index -> parse(array.optJSONObject(index)) }
        }
    }

    /** The newest released build the tag says is stable. */
    fun stable(list: List<AppRelease>): AppRelease? =
        list.filterNot { it.prerelease }.maxWithOrNull(compareVersionsComparator)

    /** The newest beta build, which is the debug channel. */
    fun beta(list: List<AppRelease>): AppRelease? =
        list.filter { it.prerelease }.maxWithOrNull(compareVersionsComparator)
            ?: list.maxWithOrNull(compareVersionsComparator)

    private fun parse(json: JSONObject?): AppRelease? {
        if (json == null) return null
        val assets = json.optJSONArray("assets") ?: JSONArray()
        val version = json.optString("tag_name").trim().removePrefix("v")
        if (version.isBlank()) return null
        val prerelease = json.optBoolean("prerelease", false)
        var selected: JSONObject? = null
        var selectedPriority = 0
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            val priority = apkAssetPriority(name, version, prerelease)
            if (priority > selectedPriority) {
                selected = asset
                selectedPriority = priority
            }
        }
        val asset = selected ?: return null
        val apkUrl = asset.optString("browser_download_url").trim()
        if (apkUrl.isBlank()) return null
        val tag = json.optString("tag_name").trim()
        if (tag.isBlank()) return null
        return AppRelease(
            tag = tag,
            version = version,
            notes = json.optString("body").trim(),
            apkUrl = apkUrl,
            apkSize = asset.optLong("size"),
            prerelease = prerelease,
            sha256 = asset.optString("digest", "").removePrefix("sha256:").takeIf { it.isNotBlank() },
        )
    }
}

/**
 * Stable releases use the exact versioned APK name; beta releases use `-debug`. The old
 * `-clean-install-debug` assets are deliberately ignored so the updater never downloads an APK
 * that is known not to carry the release signing key.
 */
internal fun apkAssetPriority(name: String, version: String, prerelease: Boolean): Int {
    if (!name.endsWith(".apk", ignoreCase = true)) return 0
    if (name.contains("clean-install-debug", ignoreCase = true)) return 0
    val preferred = if (prerelease) {
        "open-xCloud-${version}-debug.apk"
    } else {
        "open-xCloud-${version}.apk"
    }
    return if (name.equals(preferred, ignoreCase = true)) 2 else 1
}

/**
 * True when [tag] and [installed] are the same build, down to the beta number: `beta.5` and
 * `beta.6` are different builds and the update channel must not treat them as one.
 */
fun sameVersion(tag: String, installed: String): Boolean = compareVersions(tag, installed) == 0

/** True when [candidate] is a later build than [installed]. */
fun isNewer(candidate: String, installed: String): Boolean = compareVersions(candidate, installed) > 0

/** True only when both the semantic version and Android's monotonic version code advance. */
fun isInstallableUpdate(
    candidateVersion: String,
    installedVersion: String,
    candidateCode: Long,
    installedCode: Long,
): Boolean =
    isNewer(candidateVersion, installedVersion) && candidateCode > installedCode

/**
 * Orders `1.10.0` after `1.9.2`, a beta before the plain release of the same number, and
 * `0.14.0-beta.6` after `0.14.0-beta.5`.
 */
fun compareVersions(left: String, right: String): Int {
    fun parts(raw: String): Pair<List<Int>, List<String>> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val core = cleaned.substringBefore('-').substringBefore('+')
        val pre = if ('-' in cleaned) cleaned.substringAfter('-').substringBefore('+') else ""
        return core.split('.').map { it.toIntOrNull() ?: 0 } to
            pre.split('.', '-').filter { it.isNotBlank() }
    }

    val (leftNumbers, leftPre) = parts(left)
    val (rightNumbers, rightPre) = parts(right)
    for (index in 0 until maxOf(leftNumbers.size, rightNumbers.size)) {
        val a = leftNumbers.getOrElse(index) { 0 }
        val b = rightNumbers.getOrElse(index) { 0 }
        if (a != b) return a.compareTo(b)
    }
    // A release always beats a pre-release of the same number.
    if (leftPre.isEmpty() || rightPre.isEmpty()) {
        return when {
            leftPre.isEmpty() && rightPre.isEmpty() -> 0
            leftPre.isEmpty() -> 1
            else -> -1
        }
    }
    for (index in 0 until maxOf(leftPre.size, rightPre.size)) {
        val a = leftPre.getOrNull(index)
        val b = rightPre.getOrNull(index)
        if (a == null) return -1
        if (b == null) return 1
        val numberA = a.toIntOrNull()
        val numberB = b.toIntOrNull()
        val order = when {
            numberA != null && numberB != null -> numberA.compareTo(numberB)
            numberA != null -> 1
            numberB != null -> -1
            else -> a.compareTo(b)
        }
        if (order != 0) return order
    }
    return 0
}

private val compareVersionsComparator = Comparator<AppRelease> { left, right ->
    compareVersions(left.version, right.version)
}
