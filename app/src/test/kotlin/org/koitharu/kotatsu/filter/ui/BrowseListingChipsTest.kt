package org.koitharu.kotatsu.filter.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.mihon.MihonFilterMapper
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder

class BrowseListingChipsTest {

    @Test
    fun `mihon source always gets popular latest filter even when no sort orders advertised`() {
        val chips = browseListingChips(
            isDynamic = true,
            availableSortOrders = emptyList(),
            sortOrder = SortOrder.POPULARITY,
            snapshot = MangaListFilter.EMPTY,
        )
        assertEquals(
            listOf(SortOrder.POPULARITY, SortOrder.UPDATED, BrowseFilterChip),
            chips.map { it.data },
        )
        assertTrue(chips[0].isChecked)
        assertFalse(chips[1].isChecked)
    }

    @Test
    fun `latest checked only on untouched listing`() {
        val latest = browseListingChips(true, emptyList(), SortOrder.UPDATED, MangaListFilter.EMPTY)
        assertTrue(latest[1].isChecked)
        val searching = browseListingChips(
            true, emptyList(), SortOrder.UPDATED, MangaListFilter(query = "nano"),
        )
        assertFalse(searching[0].isChecked)
        assertFalse(searching[1].isChecked)
    }

    @Test
    fun `new chip only for non-mihon source supporting newest`() {
        val mihon = browseListingChips(
            true, listOf(SortOrder.NEWEST), SortOrder.POPULARITY, MangaListFilter.EMPTY,
        )
        assertFalse(mihon.any { it.data == SortOrder.NEWEST })
        val other = browseListingChips(
            false,
            listOf(SortOrder.POPULARITY, SortOrder.UPDATED, SortOrder.NEWEST),
            SortOrder.NEWEST,
            MangaListFilter.EMPTY,
        )
        assertEquals(SortOrder.NEWEST, other.last().data)
        assertTrue(other.last().isChecked)
    }

    @Test
    fun `daily and popular today only when mihon source offers them`() {
        val options = listOf(
            MihonFilterMapper.ListingSortOption(true, 2, "0", false),
            MihonFilterMapper.ListingSortOption(false, 3, "0", false),
        )
        val chips = browseListingChips(true, emptyList(), SortOrder.POPULARITY, MangaListFilter.EMPTY, options)
        assertEquals(
            listOf(SortOrder.POPULARITY, SortOrder.UPDATED, SourceSortChip(2), SourceSortChip(3), BrowseFilterChip),
            chips.map { it.data },
        )
        val active = browseListingChips(
            true, emptyList(), SortOrder.POPULARITY,
            MangaListFilter(tags = setOf(MangaTag("Sort: Daily", options[0].tagKey, MissingMangaSource("TEST")))),
            options,
        )
        assertTrue(active[2].isChecked)
        assertFalse(active[0].isChecked)
        // No options from the source: no Daily/Popular Today chips, nothing faked.
        val none = browseListingChips(true, emptyList(), SortOrder.POPULARITY, MangaListFilter.EMPTY, emptyList())
        assertFalse(none.any { it.data is SourceSortChip })
    }

    @Test
    fun `popular today for parser source advertising it`() {
        val chips = browseListingChips(
            false,
            listOf(SortOrder.POPULARITY, SortOrder.POPULARITY_TODAY),
            SortOrder.POPULARITY_TODAY,
            MangaListFilter.EMPTY,
        )
        assertTrue(chips.any { it.data == SortOrder.POPULARITY_TODAY && it.isChecked })
    }
}
