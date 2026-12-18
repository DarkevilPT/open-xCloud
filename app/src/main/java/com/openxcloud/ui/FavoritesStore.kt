package com.openxcloud.ui

import android.content.Context
import com.openxcloud.api.CloudTitle

enum class LibraryFilterMode(val label: String) {
    ALL("Filter: All"),
    MINE("Filter: My games"),
    FAVORITES("Filter: ♥ Favorites"),
    ;

    fun next(): LibraryFilterMode = entries[(ordinal + 1) % entries.size]
}

/**
 * Pure-Kotlin filter & sort engine for the game library (JVM unit-testable).
 * Priority order: Favorites first -> Recently played -> Alphabetical.
 */
object TitleLibraryFilter {
    fun filterAndSort(
        titles: List<CloudTitle>,
        favoriteProductIds: Set<String>,
        ownedProductIds: Set<String>,
        mode: LibraryFilterMode,
        query: String,
    ): List<CloudTitle> {
        val q = query.trim().lowercase()
        return titles
            .asSequence()
            .filter { title ->
                when (mode) {
                    LibraryFilterMode.ALL -> true
                    LibraryFilterMode.FAVORITES -> title.productId in favoriteProductIds
                    // The titles this account can actually start on cloud.
                    LibraryFilterMode.MINE -> title.productId in ownedProductIds
                }
            }
            .filter { title ->
                q.isEmpty() || title.name.lowercase().contains(q)
            }
            .sortedWith(
                compareByDescending<CloudTitle> { it.productId in favoriteProductIds }
                    .thenByDescending { it.isRecent }
                    .thenBy { it.name.lowercase() }
            )
            .toList()
    }
}

class FavoritesStore(context: Context) {
    companion object {
        private const val PREFS_NAME = "xcloud_tv_favorites"
        private const val KEY_FAVORITES = "favorite_product_ids"
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getAll(): Set<String> = prefs.getStringSet(KEY_FAVORITES, emptySet())?.toSet() ?: emptySet()

    fun toggle(productId: String): Set<String> {
        val next = getAll().toMutableSet()
        if (!next.add(productId)) {
            next.remove(productId)
        }
        prefs.edit().putStringSet(KEY_FAVORITES, next).apply()
        return next
    }
}
