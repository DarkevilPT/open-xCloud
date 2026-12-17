package com.openxcloud.net

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * System DNS with a DoH fallback.
 *
 * Microsoft's sign-in hosts fail to resolve on some mobile networks and VPNs, which used to abort
 * sign-in the moment the code was approved. When the system resolver throws, this asks Cloudflare
 * over HTTPS — bootstrapped on fixed IPs, so a broken resolver cannot take the bootstrap down too.
 */
internal object ResilientDns : Dns {

    private const val DOH_ENDPOINT = "https://cloudflare-dns.com/dns-query"
    private val BOOTSTRAP = listOf("1.1.1.1", "1.0.0.1")

    private val bootstrapDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            if (hostname == "cloudflare-dns.com") {
                BOOTSTRAP.map(InetAddress::getByName)
            } else {
                Dns.SYSTEM.lookup(hostname)
            }
    }

    private val doh = OkHttpClient.Builder()
        .dns(bootstrapDns)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val cache = HashMap<String, List<InetAddress>>()

    override fun lookup(hostname: String): List<InetAddress> {
        runCatching { Dns.SYSTEM.lookup(hostname) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it }

        synchronized(cache) {
            cache[hostname]?.let { if (it.isNotEmpty()) return it }
        }

        val resolved = mutableListOf<InetAddress>()
        for (type in listOf("A", "AAAA")) {
            resolved += query(hostname, type)
        }
        if (resolved.isEmpty()) throw UnknownHostException("$hostname (system DNS and DoH both failed)")

        synchronized(cache) { cache[hostname] = resolved }
        return resolved
    }

    private fun query(hostname: String, type: String): List<InetAddress> = runCatching {
        val url = "$DOH_ENDPOINT?name=${encode(hostname)}&type=$type"
        val request = Request.Builder()
            .url(url)
            .header("accept", "application/dns-json")
            .build()
        doh.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = JSONObject(response.body?.string().orEmpty())
            val answers = body.optJSONArray("Answer") ?: return emptyList()
            (0 until answers.length()).mapNotNull { index ->
                val data = answers.optJSONObject(index)?.optString("data").orEmpty()
                when {
                    data.isEmpty() -> null
                    data.contains(':') -> null
                    else -> runCatching { InetAddress.getByName(data) }.getOrNull()
                }
            }
        }
    }.getOrDefault(emptyList())

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
}

/** Shared client: resilient DNS, short timeouts, and the same pool for every Xbox endpoint. */
internal object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(ResilientDns)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** True for failures worth another attempt (DNS, timeouts, resets), not for HTTP error codes. */
    fun isTransient(error: Throwable): Boolean = error is IOException
}
