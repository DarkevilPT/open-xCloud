package com.openxcloud.ui

import com.openxcloud.api.CloudTitle
import org.junit.Assert.assertEquals
import org.junit.Test

class TitleLibraryFilterTest {
    private val sample = listOf(
        CloudTitle("T1", "P1", "Halo Infinite", isRecent = false),
        CloudTitle("T2", "P2", "Battlefield 6", isRecent = true, entitlement = true),
        CloudTitle("T3", "P3", "Forza Horizon 5", isRecent = false),
        CloudTitle("T4", "P4", "Apex Legends", isRecent = false),
    )

    @Test
    fun sortsFavoritesThenRecentThenAlphabetical() {
        val result = TitleLibraryFilter.filterAndSort(
            titles = sample,
            favoriteProductIds = setOf("P3"),
            mode = LibraryFilterMode.ALL,
            query = "",
        )
        assertEquals(listOf("P3", "P2", "P4", "P1"), result.map { it.productId })
    }

    @Test
    fun filtersByModeAndCaseInsensitiveQuery() {
        val favOnly = TitleLibraryFilter.filterAndSort(
            titles = sample,
            favoriteProductIds = setOf("P3", "P1"),
            mode = LibraryFilterMode.FAVORITES,
            query = "forza",
        )
        assertEquals(listOf("P3"), favOnly.map { it.productId })

        val ownedOnly = TitleLibraryFilter.filterAndSort(
            titles = sample,
            favoriteProductIds = emptySet(),
            mode = LibraryFilterMode.OWNED,
            query = "",
        )
        assertEquals(listOf("P2"), ownedOnly.map { it.productId })
    }

    @Test
    fun ownedTabIgnoresRecentTitlesTheAccountDoesNotOwn() {
        val result = TitleLibraryFilter.filterAndSort(
            titles = listOf(
                CloudTitle("T9", "P9", "Recent Trial", isRecent = true),
                CloudTitle("T10", "P10", "Owned Library Game", inLibrary = true),
            ),
            favoriteProductIds = emptySet(),
            mode = LibraryFilterMode.OWNED,
            query = "",
        )
        assertEquals(listOf("P10"), result.map { it.productId })
    }
}
