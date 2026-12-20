package com.openxcloud.ui

import android.content.Context
import com.openxcloud.api.CloudTitle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The catalogue and the signed-in account list on disk. A launch paints the library from here
 * while the network refreshes behind it, so only the first run of a market/language pays for the
 * whole shelf.
 */
class LibraryCache(context: Context) {

    private val file = File(context.filesDir, "library.json")

    private fun read(): JSONObject =
        runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }

    private fun write(mutate: (JSONObject) -> Unit) {
        val json = read()
        mutate(json)
        runCatching { file.writeText(json.toString()) }
    }

    /** The public shelf, keyed by market and language so a storefront switch refetches. */
    fun saveCatalog(key: String, titles: List<CloudTitle>) = write { json ->
        json.put("catalogKey", key)
        json.put("catalog", encode(titles))
    }

    fun catalog(key: String): List<CloudTitle>? {
        val json = read()
        if (json.optString("catalogKey") != key) return null
        val titles = decode(json.optJSONArray("catalog"))
        return titles.ifEmpty { null }
    }

    /** What the signed-in account can start, with the title ids the stream API needs. */
    fun saveAccount(titles: List<CloudTitle>) = write { json -> json.put("account", encode(titles)) }

    fun account(): List<CloudTitle> = decode(read().optJSONArray("account"))

    fun clearAccount() = write { json -> json.remove("account") }

    private fun encode(titles: List<CloudTitle>): JSONArray {
        val array = JSONArray()
        titles.forEach { title ->
            array.put(
                JSONObject().apply {
                    put("titleId", title.titleId)
                    put("productId", title.productId)
                    put("name", title.name)
                    put("imageUrl", title.imageUrl)
                    put("isRecent", title.isRecent)
                    put("publisher", title.publisher)
                    put("cloudPlayable", title.cloudPlayable)
                    title.entitlement?.let { put("entitlement", it) }
                    title.inLibrary?.let { put("inLibrary", it) }
                },
            )
        }
        return array
    }

    private fun decode(array: JSONArray?): List<CloudTitle> {
        if (array == null) return emptyList()
        val titles = ArrayList<CloudTitle>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val productId = item.optString("productId", "")
            if (productId.isBlank()) continue
            titles.add(
                CloudTitle(
                    titleId = item.optString("titleId", ""),
                    productId = productId,
                    name = item.optString("name", productId),
                    imageUrl = item.optString("imageUrl", ""),
                    isRecent = item.optBoolean("isRecent", false),
                    publisher = item.optString("publisher", ""),
                    cloudPlayable = item.optBoolean("cloudPlayable", true),
                    entitlement = if (item.has("entitlement")) item.optBoolean("entitlement") else null,
                    inLibrary = if (item.has("inLibrary")) item.optBoolean("inLibrary") else null,
                ),
            )
        }
        return titles
    }
}
