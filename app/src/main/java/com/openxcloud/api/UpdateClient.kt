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
)

class UpdateClient(private val client: OkHttpClient = OkHttpClient()) {

    suspend fun releases(): List<AppRelease> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://api.github.com/repos/DarkevilPT/open-xCloud/releases?per_page=40")
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("GitHub HTTP ${response.code}")
            val array = JSONArray(body)
            (0 until array.length()).mapNotNull { index -> parse(array.optJSONObject(index)) }
        }
    }

    /** The newest released build the tag says is stable. */
    fun stable(list: List<AppRelease>): AppRelease? = list.firstOrNull { !it.prerelease }

    /** The newest published build of any kind, which is the debug channel. */
    fun beta(list: List<AppRelease>): AppRelease? = list.firstOrNull()

    private fun parse(json: JSONObject?): AppRelease? {
        if (json == null) return null
        val assets = json.optJSONArray("assets") ?: JSONArray()
        var apkUrl = ""
        var apkSize = 0L
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            apkUrl = asset.optString("browser_download_url")
            apkSize = asset.optLong("size")
            break
        }
        if (apkUrl.isBlank()) return null
        val tag = json.optString("tag_name").trim()
        if (tag.isBlank()) return null
        return AppRelease(
            tag = tag,
            version = tag.removePrefix("v"),
            notes = json.optString("body").trim(),
            apkUrl = apkUrl,
            apkSize = apkSize,
            prerelease = json.optBoolean("prerelease", false),
        )
    }
}

/** True when [tag] and [installed] are the same build, ignoring a `-beta` suffix. */
fun sameVersion(tag: String, installed: String): Boolean {
    fun core(raw: String): String = raw.trim()
        .removePrefix("v")
        .removePrefix("V")
        .substringBefore('-')
        .substringBefore('+')
    return core(tag) == core(installed)
}

/** True when [candidate] is a later build than [installed]. */
fun isNewer(candidate: String, installed: String): Boolean = compareVersions(candidate, installed) > 0

/** Orders `1.10.0` after `1.9.2`, and a beta before the plain release of the same number. */
fun compareVersions(left: String, right: String): Int {
    fun parts(raw: String): Pair<List<Int>, Boolean> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val core = cleaned.substringBefore('-').substringBefore('+')
        val numbers = core.split('.').map { it.toIntOrNull() ?: 0 }
        return numbers to cleaned.contains('-')
    }
    val (leftNumbers, leftBeta) = parts(left)
    val (rightNumbers, rightBeta) = parts(right)
    for (index in 0 until maxOf(leftNumbers.size, rightNumbers.size)) {
        val a = leftNumbers.getOrElse(index) { 0 }
        val b = rightNumbers.getOrElse(index) { 0 }
        if (a != b) return a.compareTo(b)
    }
    return when {
        leftBeta == rightBeta -> 0
        leftBeta -> -1
        else -> 1
    }
}
