package com.openxcloud.api

import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * One published build. Android release metadata is read from GitHub's public Atom feed so update
 * checks do not consume the shared unauthenticated REST API rate limit. APKs are accepted only
 * when their exact channel-specific asset exists; a SHA-256 sidecar is used when present, and
 * the downloaded package is still verified by its Android signature and version metadata.
 */
data class AppRelease(
    val tag: String,
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val prerelease: Boolean,
    val sha256: String? = null,
    val changelog: String = "",
)

internal data class ReleaseCandidate(
    val tag: String,
    val version: String,
    val title: String,
    val prerelease: Boolean,
    val changelog: String = "",
)

class UpdateClient(private val client: OkHttpClient = OkHttpClient()) {

    suspend fun releases(): List<AppRelease> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(RELEASES_FEED_URL)
            .header("Accept", "application/atom+xml")
            .header("User-Agent", "open-xCloud-Android")
            .build()
        val candidates = client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("GitHub releases feed HTTP ${response.code}")
            }
            parseReleaseFeed(body)
        }
        listOfNotNull(
            latestAvailable(candidates.filterNot { it.prerelease }),
            latestAvailable(candidates.filter { it.prerelease }),
        )
    }

    /** Raw localized ticker changelogs JSON, or null when the file cannot be fetched. */
    suspend fun changelogsJson(): String? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(CHANGELOGS_URL)
            .header("Accept", "application/json")
            .header("User-Agent", "open-xCloud-Android")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            response.body?.string()?.takeIf { it.isNotBlank() }
        }
    }

    /** The newest released build the tag says is stable. */
    fun stable(list: List<AppRelease>): AppRelease? =
        list.filterNot { it.prerelease }.maxWithOrNull(compareVersionsComparator)

    /** The newest beta build, or the newest available build when no beta has an APK. */
    fun beta(list: List<AppRelease>): AppRelease? =
        list.filter { it.prerelease }.maxWithOrNull(compareVersionsComparator)
            ?: list.maxWithOrNull(compareVersionsComparator)

    private fun latestAvailable(candidates: List<ReleaseCandidate>): AppRelease? {
        val ordered = candidates.sortedWith { left, right ->
            compareVersions(right.version, left.version)
        }
        for (candidate in ordered.take(MAX_RELEASE_CANDIDATES)) {
            val assetName = expectedApkAssetName(candidate.version, candidate.prerelease)
            val apkUrl = releaseAssetUrl(candidate.tag, assetName)
            val size = apkSize(apkUrl) ?: continue
            val digest = fetchSha256("$apkUrl.sha256")
            return AppRelease(
                tag = candidate.tag,
                version = candidate.version,
                notes = candidate.title,
                apkUrl = apkUrl,
                apkSize = size,
                prerelease = candidate.prerelease,
                sha256 = digest,
                changelog = candidate.changelog,
            )
        }
        return null
    }

    private fun fetchSha256(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "open-xCloud-Android")
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            parseSha256(response.body?.string().orEmpty())
        }
    }

    private fun apkSize(url: String): Long? {
        val request = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", "open-xCloud-Android")
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                response.header("Content-Length")?.toLongOrNull()
                    ?: response.body?.contentLength()?.takeIf { it > 0 }
                    ?: 0L
            }
        }.getOrNull()
    }

    private companion object {
        const val RELEASES_FEED_URL = "https://github.com/DarkevilPT/open-xCloud/releases.atom"
        const val CHANGELOGS_URL = "https://raw.githubusercontent.com/DarkevilPT/open-xCloud/main/changelogs.json"
        const val MAX_RELEASE_CANDIDATES = 5
    }
}

internal fun parseReleaseFeed(xml: String): List<ReleaseCandidate> {
    require(!xml.contains("<!DOCTYPE", ignoreCase = true)) { "DOCTYPE is not allowed" }
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        // Android's built-in parser throws for several JAXP features that the JVM accepts.
        listOf(
            XMLConstants.FEATURE_SECURE_PROCESSING to true,
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
        ).forEach { (name, value) -> runCatching { setFeature(name, value) } }
    }
    val document = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    val entries = document.getElementsByTagNameNS(ATOM_NAMESPACE, "entry")
    return (0 until entries.length).mapNotNull { index ->
        val entry = entries.item(index) as? Element ?: return@mapNotNull null
        val links = entry.getElementsByTagNameNS(ATOM_NAMESPACE, "link")
        val link = (0 until links.length)
            .asSequence()
            .mapNotNull { links.item(it) as? Element }
            .firstOrNull { it.getAttribute("rel") == "alternate" }
            ?: return@mapNotNull null
        val uri = runCatching { URI(link.getAttribute("href")) }.getOrNull()
            ?: return@mapNotNull null
        val prefix = "/DarkevilPT/open-xCloud/releases/tag/"
        val path = uri.path.orEmpty()
        if (uri.scheme != "https" || uri.host != "github.com" || !path.startsWith(prefix)) {
            return@mapNotNull null
        }
        val tag = path.removePrefix(prefix).takeIf { '/' !in it }
            ?: return@mapNotNull null
        if (!ANDROID_RELEASE_TAG.matches(tag)) return@mapNotNull null
        val version = tag.removePrefix("v")
        val title = entry.getElementsByTagNameNS(ATOM_NAMESPACE, "title")
            .item(0)?.textContent.orEmpty().trim()
        val content = entry.getElementsByTagNameNS(ATOM_NAMESPACE, "content")
            .item(0)?.textContent.orEmpty()
        ReleaseCandidate(
            tag = tag,
            version = version,
            title = title,
            prerelease = '-' in version,
            changelog = cleanReleaseChangelog(content),
        )
    }
}

internal fun expectedApkAssetName(version: String, prerelease: Boolean): String =
    if (prerelease) "open-xCloud-$version-debug.apk" else "open-xCloud-$version.apk"

internal fun apkAssetPriority(name: String, version: String, prerelease: Boolean): Int {
    if (!name.endsWith(".apk", ignoreCase = true)) return 0
    if (name.contains("clean-install-debug", ignoreCase = true)) return 0
    return if (name.equals(expectedApkAssetName(version, prerelease), ignoreCase = true)) 2 else 1
}

internal fun releaseAssetUrl(tag: String, assetName: String): String =
    "https://github.com/DarkevilPT/open-xCloud/releases/download/" +
        "${encodePathSegment(tag)}/${encodePathSegment(assetName)}"

/**
 * Flattens a GitHub release body (HTML from the Atom feed or Markdown from the REST API) into a
 * single ticker line: headings and bullets joined by " • ", inline markup and entities removed,
 * and the trailing Install section dropped.
 */
internal fun cleanReleaseChangelog(body: String, maxChars: Int = 360): String {
    if (body.isBlank()) return ""
    var text = body
    Regex("(?is)<h[1-6][^>]*>[^<]*install[^<]*</h[1-6]>").find(text)?.let {
        text = text.substring(0, it.range.first)
    }
    Regex("(?im)^\\s*#{1,6}\\s*[^\\n]*install[^\\n]*$").find(text)?.let {
        text = text.substring(0, it.range.first)
    }
    text = Regex("\\[([^\\]]+)\\]\\([^)]*\\)").replace(text) { it.groupValues[1] }
    text = text
        .replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), " • ")
        .replace(Regex("(?m)^\\s*[-*+]\\s+"), " • ")
        .replace(Regex("(?i)</(?:li|p|h[1-6]|div|tr)>|<br\\s*/?>"), " • ")
        .replace(Regex("<[^>]*>"), "")
        .replace("**", "")
        .replace("__", "")
        .replace("`", "")
    text = decodeHtmlEntities(text)
    text = text.replace(Regex("\\s+"), " ").trim()
    text = text.replace(Regex("(?:•\\s*)+"), "• ").trim(' ', '•')
    if (text.length <= maxChars) return text
    var cut = text.take(maxChars)
    val space = cut.lastIndexOf(' ')
    if (space > maxChars / 2) cut = cut.substring(0, space)
    return cut.trimEnd(' ', '•', ',', ';', ':') + "…"
}

private fun decodeHtmlEntities(input: String): String {
    var text = input
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace("&mdash;", "—")
        .replace("&ndash;", "–")
        .replace("&hellip;", "…")
    text = Regex("&#(\\d+);").replace(text) { match ->
        match.groupValues[1].toIntOrNull()?.takeIf { it in 1..0x10FFFF }
            ?.let { String(Character.toChars(it)) } ?: match.value
    }
    text = Regex("&#x([0-9a-fA-F]+);").replace(text) { match ->
        match.groupValues[1].toIntOrNull(16)?.takeIf { it in 1..0x10FFFF }
            ?.let { String(Character.toChars(it)) } ?: match.value
    }
    return text.replace("&amp;", "&")
}

/** Parses localized ticker changelogs: release tag -> language tag -> single-line text. */
internal fun parseChangelogs(json: String): Map<String, Map<String, String>> {
    if (json.isBlank()) return emptyMap()
    val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
    val result = linkedMapOf<String, Map<String, String>>()
    val tags = root.keys()
    while (tags.hasNext()) {
        val tag = tags.next()
        val entry = root.optJSONObject(tag) ?: continue
        val lines = linkedMapOf<String, String>()
        val languages = entry.keys()
        while (languages.hasNext()) {
            val language = languages.next()
            val line = entry.optString(language, "").trim()
            if (line.isNotEmpty()) lines[language] = line
        }
        if (lines.isNotEmpty()) result[tag] = lines
    }
    return result
}

/** Picks the changelog for [tag] in [languageTag], falling back to its base language and English. */
internal fun localizedChangelog(
    tag: String,
    languageTag: String,
    changelogs: Map<String, Map<String, String>>,
): String? {
    if (changelogs.isEmpty()) return null
    val wanted = normalizeReleaseTag(tag)
    val entry = changelogs[tag]
        ?: changelogs.entries.firstOrNull {
            normalizeReleaseTag(it.key).equals(wanted, ignoreCase = true)
        }?.value
        ?: return null
    entry[languageTag]?.takeIf { it.isNotBlank() }?.let { return it }
    val base = languageTag.substringBefore('-').substringBefore('_').lowercase()
    entry[base]?.takeIf { it.isNotBlank() }?.let { return it }
    entry.entries.firstOrNull { (key, value) ->
        value.isNotBlank() && key.substringBefore('-').substringBefore('_').lowercase() == base
    }?.let { return it.value }
    return entry["en"]?.takeIf { it.isNotBlank() }
}

private fun normalizeReleaseTag(tag: String): String =
    tag.trim().removePrefix("v").removePrefix("V")

internal fun parseSha256(content: String): String? {
    val hash = content.trim().split(Regex("\\s+"), limit = 2).firstOrNull().orEmpty()
    return hash.takeIf { SHA256_PATTERN.matches(it) }?.lowercase()
}

private fun encodePathSegment(value: String): String =
    java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

private const val ATOM_NAMESPACE = "http://www.w3.org/2005/Atom"
private val ANDROID_RELEASE_TAG =
    Regex("^v?\\d+\\.\\d+\\.\\d+(?:-(?:alpha|beta|rc)(?:[.-][0-9A-Za-z]+)*)?(?:\\+[0-9A-Za-z.-]+)?$")
private val SHA256_PATTERN = Regex("(?i)^[a-f0-9]{64}$")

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
