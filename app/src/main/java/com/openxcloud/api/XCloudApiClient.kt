package com.openxcloud.api

import android.util.Log

import com.openxcloud.diagnostics.Diagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class CloudTitle(
    val titleId: String,
    val productId: String,
    val name: String,
    val imageUrl: String = "",
    val isRecent: Boolean = false,
    val publisher: String = "",
    val cloudPlayable: Boolean = true,
    /** The session service's own answer to "can this account start it": null means unknown. */
    val entitlement: Boolean? = null,
    /** True when the title is already in the account's library, which counts as ownership too. */
    val inLibrary: Boolean? = null,
) {
    /** True when the account can launch this title, whether through ownership or its library. */
    val owned: Boolean get() = entitlement == true || inLibrary == true
}

data class PlaySessionInfo(
    val sessionPath: String,
    val state: String,
)

data class RemoteIceCandidate(
    val candidate: String,
    val sdpMid: String,
    val sdpMLineIndex: Int,
)

class XCloudApiClient {
    companion object {
        private const val TAG = "XCloudApi"
        // Official Microsoft Game Pass Cloud Gaming catalog SIGL (excludes unowned BYOG games)
        private const val GAMEPASS_CLOUD_SIGL_ID = "29a81209-df6f-41fd-a528-2ae6b91f719c"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val http = com.openxcloud.net.Http.client

    /** The host that answered the title list, so the stream uses the same one. */
    @Volatile
    var lastWorkingHost: String = ""

    /** The storefront the catalogue was actually read from; empty until one answered. */
    var catalogueMarket: String = ""

    /** The entitlement fields a few titles carried, so Diagnostics can show what the service says. */
    @Volatile
    var entitlementSample: String = ""
        private set

    /** Cloud hosts worth trying when the region host does not answer the title list. */
    /** The server the person prefers, tried before the account's own host. */
    @Volatile
    var preferredRegion: String = ""

    internal fun libraryHostCandidates(host: String): List<String> {
        val region = host.substringBefore('.')
        val candidates = linkedSetOf<String>()
        if (preferredRegion.isNotBlank()) {
            candidates.add("$preferredRegion.core.gssv-play-prod.xboxlive.com")
        }
        candidates.add(host)
        candidates.add("xgpuwebf2p.gssv-play-prod.xboxlive.com")
        candidates.add("xgpuweb.gssv-play-prod.xboxlive.com")
        candidates.add("$region.core.gssv-play-prod.xboxlive.com")
        candidates.add("$region.core.gssv-play-prodxhome.xboxlive.com")
        return candidates.filter { it.isNotBlank() }
    }

    suspend fun fetchTitles(
        host: String,
        gsToken: String,
        onPartial: ((List<CloudTitle>) -> Unit)? = null,
    ): List<CloudTitle> = withContext(Dispatchers.IO) {
        var lastFailure = ""
        for (candidate in libraryHostCandidates(host)) {
            try {
                val titles = fetchTitlesFrom(candidate, gsToken, if (candidate == host) onPartial else null)
                if (titles.isNotEmpty()) {
                    lastWorkingHost = candidate
                    return@withContext titles
                }
                lastFailure = "no titles from $candidate"
            } catch (e: Exception) {
                lastFailure = "$candidate: ${e.message?.take(80)}"
            }
        }
        throw IOException(lastFailure.ifBlank { "The account title list was empty." })
    }

    private suspend fun fetchTitlesFrom(
        host: String,
        gsToken: String,
        onPartial: ((List<CloudTitle>) -> Unit)? = null,
    ): List<CloudTitle> = withContext(Dispatchers.IO) {
        // Both lists are independent, so ask for them together: the account list is what a game
        // launch needs, and the recently played shelf fills the UI while the rest resolves.
        val (recentEntries, allEntries) = coroutineScope {
            val recent = async {
                extractTitleEntries(runCatching { getJson("https://$host/v2/titles/mru?mr=25", gsToken) }.getOrNull())
            }
            val all = async {
                extractTitleEntries(runCatching { getJson("https://$host/v2/titles", gsToken) }.getOrNull())
            }
            recent.await() to all.await()
        }

        // 1. Immediately resolve & emit recently played titles (< 1s)
        val accountEntries = allEntries.associateBy { it.productId.lowercase() }
        val recentMeta = resolveProductMetaFast(recentEntries.map { it.productId })
        val recentTitles = recentEntries.map { e ->
            val meta = recentMeta[e.productId]
            val accountEntry = accountEntries[e.productId.lowercase()]
            CloudTitle(
                titleId = e.titleId,
                productId = e.productId,
                name = meta?.title ?: e.titleId,
                imageUrl = meta?.imageUrl.orEmpty(),
                isRecent = true,
                entitlement = accountEntry?.hasEntitlement,
                inLibrary = accountEntry?.inLibrary,
            )
        }
        if (recentTitles.isNotEmpty()) {
            onPartial?.invoke(recentTitles)
        }
        entitlementSample = allEntries.take(3).joinToString("; ") { entry ->
            entry.productId.take(10) + "=" + entry.flags.entries.joinToString(",") { it.key + ":" + it.value }
        }.take(400)
        val seenProducts = recentEntries.map { it.productId }.toMutableSet()
        val playableOther = allEntries.filter { entry -> seenProducts.add(entry.productId) }

        val otherMeta = resolveProductMetaFast(playableOther.map { it.productId })
        val otherTitles = playableOther.map { e ->
            val meta = otherMeta[e.productId]
            CloudTitle(
                titleId = e.titleId,
                productId = e.productId,
                name = meta?.title?.takeIf { it.isNotBlank() } ?: e.titleId,
                imageUrl = meta?.imageUrl.orEmpty(),
                isRecent = false,
                publisher = meta?.publisher.orEmpty(),
                cloudPlayable = meta?.xcloudTitleId?.isNotBlank() ?: true,
                entitlement = e.hasEntitlement,
                inLibrary = e.inLibrary,
            )
        }.sortedBy { it.name.lowercase() }

        recentTitles + otherTitles
    }

    /**
     * The public Game Pass cloud shelf — every title play.xbox.com lists when nobody is signed in
     * (300+), each with its artwork and store metadata. Browsable with no account.
     */
    /**
     * The cloud shelf for [market], and for the first of [fallbackMarkets] that answers with
     * anything when this one does not.
     *
     * Xbox Cloud Gaming is not sold everywhere: a country it does not serve gets an empty shelf
     * rather than an error, which is the whole catalogue disappearing for a signed-in account that
     * works. The shelf that does answer is the one every price and title lookup below is then made
     * against, so a shop listing never mixes two storefronts.
     */
    suspend fun fetchPublicCatalog(
        market: String = "US",
        language: String = "en-US",
        onPartial: ((List<CloudTitle>) -> Unit)? = null,
        fallbackMarkets: List<String> = emptyList(),
    ): List<CloudTitle> = withContext(Dispatchers.IO) {
        var served = market
        var ids = fetchCloudShelfIds(market, language)
        for (candidate in fallbackMarkets) {
            if (ids.isNotEmpty()) break
            if (candidate.equals(market, ignoreCase = true)) continue
            ids = fetchCloudShelfIds(candidate, language)
            if (ids.isNotEmpty()) {
                served = candidate
                Diagnostics.event("catalogue shelf empty for $market, using $candidate")
            }
        }
        if (ids.isEmpty()) throw IOException("The Xbox catalogue returned no games.")
        catalogueMarket = served

        val titles = mutableListOf<CloudTitle>()
        for (chunk in ids.chunked(50)) {
            val meta = resolveProductMetaFast(chunk, served, language)
            chunk.forEach { productId ->
                val m = meta[productId] ?: return@forEach
                titles.add(
                    CloudTitle(
                        titleId = m.xcloudTitleId,
                        productId = productId,
                        name = m.title,
                        imageUrl = m.imageUrl,
                        publisher = m.publisher,
                        cloudPlayable = m.xcloudTitleId.isNotBlank(),
                    ),
                )
            }
            onPartial?.invoke(titles.sortedBy { it.name.lowercase() })
        }
        titles.sortedBy { it.name.lowercase() }
    }

    /** Product ids of the cloud shelf; the first entry of the answer is the shelf metadata. */
    private fun fetchCloudShelfIds(market: String, language: String): List<String> {
        val url = "https://catalog.gamepass.com/sigls/v3?id=$GAMEPASS_CLOUD_SIGL_ID" +
            "&market=$market&language=$language&subscriptionContext=none&platformContext=PC"
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val arr = JSONArray(resp.body?.string().orEmpty())
                val ids = LinkedHashSet<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val id = arr.optJSONObject(i)?.optString("id", "").orEmpty()
                    if (id.isNotBlank()) ids.add(id)
                }
                ids.toList()
            }
        }.getOrElse {
            Log.w(TAG, "Failed fetching the cloud shelf: ${it.message}")
            emptyList()
        }
    }

    private data class RawTitleEntry(
        val titleId: String,
        val productId: String,
        val hasEntitlement: Boolean?,
        val inLibrary: Boolean? = null,
        /** Entitlement-ish fields as the service spelled them, for diagnostics. */
        val flags: Map<String, String> = emptyMap(),
    )

    private data class ProductMeta(
        val title: String,
        val imageUrl: String,
        val isByogOnly: Boolean,
        val xcloudTitleId: String = "",
        val publisher: String = "",
    )

    private fun extractTitleEntries(raw: JSONObject?): List<RawTitleEntry> {
        val arr = raw?.optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<RawTitleEntry>()
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val titleId = item.optString("titleId", "")
            val details = item.optJSONObject("details")
            val productId = details?.optString("productId", "").orEmpty()
            val hasEntitlement = when {
                details != null && details.has("hasEntitlement") -> details.optBoolean("hasEntitlement")
                item.has("hasEntitlement") -> item.optBoolean("hasEntitlement")
                else -> null
            }
            // The service also reports where a title lives (entitlement, inLibrary, userPrograms),
            // and a title sitting in the library is one the account already owns.
            val flags = linkedMapOf<String, String>()
            listOfNotNull(details, item).forEach { source ->
                val names = source.keys()
                while (names.hasNext()) {
                    val name = names.next()
                    val lower = name.lowercase()
                    if (!(lower.contains("entitle") || lower.contains("library") ||
                            lower.contains("owned") || lower.contains("program"))
                    ) {
                        continue
                    }
                    val value = source.opt(name)?.toString().orEmpty()
                    if (value.isNotBlank()) flags[name] = value.take(60)
                }
            }
            val inLibrary = flags.entries.firstOrNull { it.key.contains("library", true) }?.let {
                it.value.equals("true", true) || it.value.contains("library", true)
            }
            if (titleId.isNotBlank() && productId.isNotBlank()) {
                out.add(RawTitleEntry(titleId, productId, hasEntitlement, inLibrary, flags))
            }
        }
        return out
    }

    private fun fetchGamePassCloudSiglIds(): Set<String> {
        val url = "https://catalog.gamepass.com/sigls/v2?id=$GAMEPASS_CLOUD_SIGL_ID&market=US&language=en-US"
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptySet()
                val arr = JSONArray(resp.body?.string().orEmpty())
                val ids = HashSet<String>(arr.length())
                for (i in 1 until arr.length()) {
                    val id = arr.optJSONObject(i)?.optString("id", "").orEmpty()
                    if (id.isNotBlank()) ids.add(id)
                }
                ids
            }
        }.getOrElse {
            Log.w(TAG, "Failed fetching Game Pass Cloud SIGL: ${it.message}")
            emptySet()
        }
    }

    /**
     * Uses Xbox Game Pass's lightweight `RemoteLowJade0` hydration endpoint (~20 KB per 50 titles)
     * returning `ProductTitle`, `Image_Tile`/`Image_Poster` CDN URLs, and subscription `Programs`.
     */
    private suspend fun resolveProductMetaFast(
        productIds: List<String>,
        market: String = "US",
        language: String = "en-US",
    ): Map<String, ProductMeta> {
        // Hydration is capped at 50 products per request; the batches are independent, so the
        // whole shelf resolves in one round trip's worth of time instead of one per batch.
        val batches = coroutineScope {
            productIds.chunked(50)
                .filter { it.isNotEmpty() }
                .map { chunk -> async { resolveProductMetaBatch(chunk, market, language) } }
                .map { it.await() }
        }
        val meta = LinkedHashMap<String, ProductMeta>(productIds.size)
        batches.forEach { meta.putAll(it) }
        return meta
    }

    private suspend fun resolveProductMetaBatch(
        chunk: List<String>,
        market: String,
        language: String,
    ): Map<String, ProductMeta> = withContext(Dispatchers.IO) {
        val meta = mutableMapOf<String, ProductMeta>()
        val payload = JSONObject().put("Products", JSONArray(chunk))
        val req = Request.Builder()
            .url("https://catalog.gamepass.com/products?market=$market&language=$language&hydration=RemoteLowJade0")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val products = json.optJSONObject("Products") ?: return@use
                    val keys = products.keys()
                    while (keys.hasNext()) {
                        val pid = keys.next()
                        val p = products.optJSONObject(pid) ?: continue
                        val title = p.optString("ProductTitle", "").ifBlank { pid }
                        val rawUrl = p.optJSONObject("Image_Tile")?.optString("URL", "").orEmpty()
                            .ifBlank { p.optJSONObject("Image_Poster")?.optString("URL", "").orEmpty() }
                        val imgUrl = when {
                            rawUrl.startsWith("//") -> "https:$rawUrl?w=360&h=240&q=80&mode=crop"
                            rawUrl.startsWith("http") -> "$rawUrl?w=360&h=240&q=80&mode=crop"
                            else -> ""
                        }
                        val programsArr = p.optJSONObject("XCloudOfferings")
                            ?.optJSONObject("XGPU")
                            ?.optJSONArray("Programs")
                        val programs = mutableSetOf<String>()
                        if (programsArr != null) {
                            for (j in 0 until programsArr.length()) {
                                programs.add(programsArr.optString(j, "").uppercase())
                            }
                        }
                        val isByogOnly = programs.isNotEmpty() && programs.all { it == "BYOG" }
                        meta[pid] = ProductMeta(
                            title = title,
                            imageUrl = imgUrl,
                            isByogOnly = isByogOnly,
                            xcloudTitleId = p.optString("XCloudTitleId", "").ifBlank { pid },
                            publisher = p.optString("PublisherName", ""),
                        )
                    }
                }
            }
        }.onFailure { Log.w(TAG, "GamePass catalog batch failed: ${it.message}") }
        meta
    }

    suspend fun startCloudSession(
        host: String,
        gsToken: String,
        titleId: String,
        width: Int,
        height: Int,
        locale: String = "en-US",
    ): PlaySessionInfo = withContext(Dispatchers.IO) {
        val deviceInfo = JSONObject().apply {
            put("appInfo", JSONObject().apply {
                put("env", JSONObject().apply {
                    put("clientAppId", "Microsoft.GamingApp")
                    put("clientAppType", "native")
                    put("clientAppVersion", "2203.1001.4.0")
                    put("clientSdkVersion", "8.5.2")
                    put("httpEnvironment", "prod")
                    put("sdkInstallId", "")
                })
            })
            put("dev", JSONObject().apply {
                put("hw", JSONObject().apply {
                    put("make", "Microsoft")
                    put("model", "Surface Pro")
                    put("sdktype", "native")
                })
                put("os", JSONObject().apply {
                    put("name", "Windows 11")
                    put("ver", "22631.2715")
                    put("platform", "desktop")
                })
                put("displayInfo", JSONObject().apply {
                    put("dimensions", JSONObject().apply {
                        put("widthInPixels", width)
                        put("heightInPixels", height)
                    })
                    put("pixelDensity", JSONObject().apply {
                        put("dpiX", 1)
                        put("dpiY", 1)
                    })
                })
            })
        }.toString()

        val payload = JSONObject().apply {
            put("titleId", titleId)
            put("systemUpdateGroup", "")
            put("clientSessionId", "")
            put("settings", JSONObject().apply {
                put("nanoVersion", "V3;WebrtcTransport.dll")
                put("enableTextToSpeech", false)
                put("highContrast", 0)
                put("locale", locale)
                put("useIceConnection", false)
                put("timezoneOffsetMinutes", 120)
                put("sdkType", "web")
                put("osName", "windows")
            })
            put("serverId", "")
            put("fallbackRegionNames", JSONArray())
        }

        val req = Request.Builder()
            .url("https://$host/v5/sessions/cloud/play")
            .header("Authorization", "Bearer $gsToken")
            .header("X-MS-Device-Info", deviceInfo)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()

        http.newCall(req).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("startCloudSession failed (${resp.code}): $txt")
            val json = JSONObject(txt)
            PlaySessionInfo(
                sessionPath = json.getString("sessionPath").trimStart('/'),
                state = json.optString("state", "Provisioning"),
            )
        }
    }

    suspend fun waitForProvisioned(
        host: String,
        gsToken: String,
        sessionPath: String,
        fetchMsalTransferToken: suspend () -> String,
        onStatus: (String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        var msalSent = false
        // The console transfer token is independent of the blade state, so ask for it while the
        // session is still provisioning instead of after ReadyToConnect: one less round trip on
        // the critical path of every launch.
        val prefetchedMsal = coroutineScope { async { runCatching { fetchMsalTransferToken() }.getOrNull() } }
        while (true) {
            val json = getJson("https://$host/$sessionPath/state", gsToken)
            val state = json.optString("state", "")
            Log.d(TAG, "Session state: $state")
            when (state) {
                "Provisioned" -> return@withContext
                "ReadyToConnect" -> {
                    if (!msalSent) {
                        msalSent = true
                        onStatus("Authorizing cloud session (MSAL connect)...")
                        val lpt = prefetchedMsal.await() ?: fetchMsalTransferToken()
                        postJson(
                            "https://$host/$sessionPath/connect",
                            gsToken,
                            JSONObject().put("userToken", lpt),
                        )
                    } else {
                        onStatus("Finalizing cloud session...")
                    }
                }
                "Failed" -> {
                    val err = json.optJSONObject("errorDetails")?.optString("message", txtOrEmpty(json))
                    throw IOException("Cloud session failed: $err")
                }
                "WaitingForResources" -> {
                    val waitSec = json.optInt("waitingTimes", 0)
                    onStatus(if (waitSec > 0) "Waiting in queue (~${waitSec}s)..." else "Waiting for cloud blade...")
                }
                else -> onStatus("Provisioning ($state)...")
            }
            delay(700L)
        }
    }

    suspend fun exchangeSdp(
        host: String,
        gsToken: String,
        sessionPath: String,
        offerSdp: String,
    ): String = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("messageType", "offer")
            put("sdp", offerSdp)
            put("configuration", JSONObject().apply {
                put("chatConfiguration", JSONObject().apply {
                    put("bytesPerSample", 2)
                    put("expectedClipDurationMs", 20)
                    put("format", JSONObject().apply {
                        put("codec", "opus")
                        put("container", "webm")
                    })
                    put("numChannels", 1)
                    put("sampleFrequencyHz", 24000)
                })
                put("chat", JSONObject().put("minVersion", 1).put("maxVersion", 1))
                put("control", JSONObject().put("minVersion", 1).put("maxVersion", 3))
                put("input", JSONObject().put("minVersion", 1).put("maxVersion", 8))
                put("message", JSONObject().put("minVersion", 1).put("maxVersion", 1))
            })
        }
        postJson("https://$host/$sessionPath/sdp", gsToken, payload)

        // Poll GET /sdp until 200 (204 means server still preparing answer)
        val result = pollUntil200("https://$host/$sessionPath/sdp", gsToken)
        val exchangeResp = JSONObject(result.getString("exchangeResponse"))
        val sdpAnswer = exchangeResp.optString("sdp", "")
        if (sdpAnswer.isBlank()) throw IOException("Empty SDP answer: $result")
        sdpAnswer
    }

    suspend fun exchangeIce(
        host: String,
        gsToken: String,
        sessionPath: String,
        candidate: String,
        sdpMid: String,
        sdpMLineIndex: Int,
    ): List<RemoteIceCandidate> = withContext(Dispatchers.IO) {
        val candObj = JSONObject().apply {
            put("candidate", candidate)
            put("sdpMid", sdpMid)
            put("sdpMLineIndex", sdpMLineIndex)
        }
        val payload = JSONObject().apply {
            put("messageType", "iceCandidate")
            put("candidate", candObj.toString())
        }
        postJson("https://$host/$sessionPath/ice", gsToken, payload)

        val result = pollUntil200("https://$host/$sessionPath/ice", gsToken, maxAttempts = 30)
        val exchangeRaw = result.optString("exchangeResponse", "[]")
        val list = mutableListOf<RemoteIceCandidate>()
        val arr = JSONArray(exchangeRaw)
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val cStr = item.optString("candidate", "")
            if (cStr.isNotBlank() && cStr != "a=end-of-candidates") {
                list.add(
                    RemoteIceCandidate(
                        candidate = cStr,
                        sdpMid = item.optString("sdpMid", "0"),
                        sdpMLineIndex = item.optInt("sdpMLineIndex", 0),
                    )
                )
            }
        }
        list
    }

    suspend fun sendKeepalive(host: String, gsToken: String, sessionPath: String) = withContext(Dispatchers.IO) {
        runCatching {
            postJson("https://$host/$sessionPath/keepalive", gsToken, JSONObject())
        }.onFailure { Log.w(TAG, "Keepalive failed: ${it.message}") }
    }

    suspend fun stopSession(host: String, gsToken: String, sessionPath: String) = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://$host/$sessionPath")
                .header("Authorization", "Bearer $gsToken")
                .delete()
                .build()
            http.newCall(req).execute().close()
        }
    }

    private fun getJson(url: String, gsToken: String): JSONObject {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $gsToken")
            .header("x-gssv-client", "XboxComBrowser")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("GET $url failed (${resp.code}): $txt")
            return if (txt.isBlank()) JSONObject() else JSONObject(txt)
        }
    }

    private fun postJson(url: String, gsToken: String, payload: JSONObject) {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $gsToken")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        http.newCall(req).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("POST $url failed (${resp.code}): $txt")
        }
    }

    private suspend fun pollUntil200(url: String, gsToken: String, maxAttempts: Int = 60): JSONObject {
        repeat(maxAttempts) {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $gsToken")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.code == 204) {
                    // Server still processing
                } else if (resp.isSuccessful) {
                    val txt = resp.body?.string().orEmpty()
                    if (txt.isNotBlank()) return JSONObject(txt)
                } else {
                    val txt = resp.body?.string().orEmpty()
                    throw IOException("Poll $url failed (${resp.code}): $txt")
                }
            }
            delay(500L)
        }
        throw IOException("Timed out polling $url")
    }

    private fun txtOrEmpty(json: JSONObject): String = json.toString()
}
