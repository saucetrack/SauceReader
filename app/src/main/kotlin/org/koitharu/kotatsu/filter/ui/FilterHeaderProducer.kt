package org.koitharu.kotatsu.filter.ui

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.titleResId
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.filter.data.PersistableFilter
import org.koitharu.kotatsu.filter.ui.model.FilterHeaderModel
import org.koitharu.kotatsu.mihon.MihonFilterMapper
import org.koitharu.kotatsu.filter.ui.model.FilterProperty
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterCapabilities
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.toTitleCase
import org.koitharu.kotatsu.search.domain.MangaSearchRepository
import javax.inject.Inject
import androidx.appcompat.R as appcompatR

class FilterHeaderProducer @Inject constructor(
    private val searchRepository: MangaSearchRepository,
) {

    fun observeHeader(filterCoordinator: FilterCoordinator): Flow<FilterHeaderModel> {
        return combine(
            filterCoordinator.savedFilters,
            filterCoordinator.tags,
            filterCoordinator.observe(),
            filterCoordinator.sortOrder,
            filterCoordinator.sourceListingOptions,
        ) { saved, tags, snapshot, sortOrders, listingOptions ->
            val chipList = createChipsList(
                source = filterCoordinator.mangaSource,
                capabilities = filterCoordinator.capabilities,
                savedFilters = saved,
                tagsProperty = tags,
                snapshot = snapshot.listFilter,
                sortOrder = snapshot.sortOrder,
                availableSortOrders = sortOrders.availableItems,
                isDynamic = filterCoordinator.isDynamicFilter,
                listingOptions = listingOptions,
                limit = 12,
            )
            FilterHeaderModel(
                chips = chipList,
                sortOrder = snapshot.sortOrder,
                isFilterApplied = !snapshot.listFilter.isEmpty(),
            )
        }
    }

    private suspend fun createChipsList(
        source: MangaSource,
        capabilities: MangaListFilterCapabilities,
        savedFilters: FilterProperty<PersistableFilter>,
        tagsProperty: FilterProperty<MangaTag>,
        snapshot: MangaListFilter,
        sortOrder: SortOrder,
        availableSortOrders: List<SortOrder>,
        isDynamic: Boolean,
        listingOptions: List<MihonFilterMapper.ListingSortOption>,
        limit: Int,
    ): List<ChipsView.ChipModel> {
        val result = ArrayDeque<ChipsView.ChipModel>(savedFilters.availableItems.size + limit + 3)
        val activeSavedFilter = savedFilters.selectedItems.singleOrNull()
        if (isDynamic) {
            // Dynamic Mihon sources encode their filters into tags; show only the active ones (the real
            // sort lives on the toolbar button, so it's excluded here). DB tag suggestions don't map to
            // the source's FilterList, so they are not shown.
            for (tag in tagsProperty.selectedItems - activeSavedFilter?.filter?.tags.orEmpty()) {
                if (tag.key.startsWith(MihonFilterMapper.SORT_KEY_PREFIX)) {
                    continue
                }
                result.addFirst(
                    ChipsView.ChipModel(
                        title = tag.title,
                        isChecked = true,
                        data = tag,
                    ),
                )
            }
        } else if (snapshot.query.isNullOrEmpty() || capabilities.isSearchWithFiltersSupported) {
            val selectedTags = tagsProperty.selectedItems.toMutableSet()
            var tags = if (selectedTags.isEmpty()) {
                searchRepository.getTagsSuggestion("", limit, source)
            } else {
                searchRepository.getTagsSuggestion(selectedTags).take(limit)
            }
            if (tags.size < limit) {
                tags = tags + tagsProperty.availableItems.take(limit - tags.size)
            }
            activeSavedFilter?.let { selectedTags.removeAll(it.filter.tags) }
            for (tag in tags) {
                val model = ChipsView.ChipModel(
                    title = tag.title,
                    isChecked = selectedTags.remove(tag),
                    data = tag,
                )
                if (model.isChecked) {
                    result.addFirst(model)
                } else {
                    result.addLast(model)
                }
            }
            for (tag in selectedTags) {
                val model = ChipsView.ChipModel(
                    title = tag.title,
                    isChecked = true,
                    data = tag,
                )
                result.addFirst(model)
            }
        }
        snapshot.locale?.let {
            result.addFirst(
                ChipsView.ChipModel(
                    title = it.getDisplayName(it).toTitleCase(it),
                    icon = R.drawable.ic_language,
                    isCloseable = true,
                    data = it,
                ),
            )
        }
        snapshot.types.forEach {
            result.addFirst(
                ChipsView.ChipModel(
                    titleResId = it.titleResId,
                    isCloseable = true,
                    data = it,
                ),
            )
        }
        snapshot.demographics.forEach {
            result.addFirst(
                ChipsView.ChipModel(
                    titleResId = it.titleResId,
                    isCloseable = true,
                    data = it,
                ),
            )
        }
        snapshot.contentRating.forEach {
            result.addFirst(
                ChipsView.ChipModel(
                    titleResId = it.titleResId,
                    isCloseable = true,
                    data = it,
                ),
            )
        }
        snapshot.states.forEach {
            result.addFirst(
                ChipsView.ChipModel(
                    titleResId = it.titleResId,
                    isCloseable = true,
                    data = it,
                ),
            )
        }
        if (!snapshot.query.isNullOrEmpty()) {
            result.addFirst(
                ChipsView.ChipModel(
                    title = snapshot.query,
                    icon = appcompatR.drawable.abc_ic_search_api_material,
                    isCloseable = true,
                    data = snapshot.query,
                ),
            )
        }
        if (!snapshot.author.isNullOrEmpty()) {
            result.addFirst(
                ChipsView.ChipModel(
                    title = snapshot.author,
                    icon = R.drawable.ic_user,
                    isCloseable = true,
                    data = snapshot.author,
                ),
            )
        }
        val hasTags = result.any { it.data is MangaTag }
        if (hasTags) {
            result.addFirst(moreTagsChip())
        }
        savedFilters.availableItems.asReversed().forEach { saved ->
            result.addFirst(
                ChipsView.ChipModel(
                    title = saved.name,
                    isChecked = saved in savedFilters.selectedItems,
                    isCheckedIconVisible = false,
                    data = saved,
                ),
            )
        }
        val listingChips = browseListingChips(isDynamic, availableSortOrders, sortOrder, snapshot, listingOptions)
        listingChips.asReversed().forEach { result.addFirst(it) }
        return result
    }

    private fun moreTagsChip() = ChipsView.ChipModel(
        titleResId = R.string.genres,
        icon = R.drawable.ic_tag,
        isDropdown = true,
    )
}


/**
 * Komikku-style in-source browse chips: Popular | Latest | Filter | New.
 * For Mihon (dynamic) sources Popular/Latest are ALWAYS shown: every Mihon extension serves
 * getPopularManga, and Latest maps to getLatestUpdates (sources without it fall back to
 * Popular in the repository, so the chip never dead-ends). Gating on availableSortOrders hid
 * them whenever the lazy repository had not resolved yet or the source did not advertise
 * UPDATED. New only where a non-Mihon source really supports a newest/added listing.
 */
internal fun browseListingChips(
    isDynamic: Boolean,
    availableSortOrders: List<SortOrder>,
    sortOrder: SortOrder,
    snapshot: MangaListFilter,
    listingOptions: List<MihonFilterMapper.ListingSortOption> = emptyList(),
): List<ChipsView.ChipModel> {
    val hasSourceSort = snapshot.tags.any { it.key.startsWith(MihonFilterMapper.SORT_KEY_PREFIX) }
    val isListingActive = !hasSourceSort && snapshot.isEmpty()
    val listingChips = ArrayList<ChipsView.ChipModel>(4)
    if (isDynamic || SortOrder.POPULARITY in availableSortOrders) {
        listingChips += ChipsView.ChipModel(
            titleResId = R.string.popular,
            isChecked = isListingActive && sortOrder == SortOrder.POPULARITY,
            isCheckedIconVisible = false,
            data = SortOrder.POPULARITY,
        )
    }
    if (isDynamic || SortOrder.UPDATED in availableSortOrders) {
        listingChips += ChipsView.ChipModel(
            titleResId = R.string.latest,
            isChecked = isListingActive && sortOrder == SortOrder.UPDATED,
            isCheckedIconVisible = false,
            data = SortOrder.UPDATED,
        )
    }
    // Daily / Popular Today only where the source really offers that listing:
    // Mihon via its own sort control, parser sources via POPULARITY_TODAY.
    for (option in listingOptions) {
        listingChips += ChipsView.ChipModel(
            titleResId = if (option.isDaily) R.string.daily else R.string.popular_today,
            isChecked = snapshot.tags.any { it.key == option.tagKey },
            isCheckedIconVisible = false,
            data = SourceSortChip(option.index),
        )
    }
    if (!isDynamic && SortOrder.POPULARITY_TODAY in availableSortOrders) {
        listingChips += ChipsView.ChipModel(
            titleResId = R.string.popular_today,
            isChecked = isListingActive && sortOrder == SortOrder.POPULARITY_TODAY,
            isCheckedIconVisible = false,
            data = SortOrder.POPULARITY_TODAY,
        )
    }
    listingChips += ChipsView.ChipModel(
        titleResId = R.string.filter,
        isChecked = snapshot.hasNonSearchOptions(),
        isCheckedIconVisible = false,
        data = BrowseFilterChip,
    )
    if (!isDynamic) {
        val newOrder = listOf(SortOrder.NEWEST, SortOrder.ADDED).firstOrNull { it in availableSortOrders }
        if (newOrder != null) {
            listingChips += ChipsView.ChipModel(
                titleResId = R.string.new_stories,
                isChecked = isListingActive && sortOrder == newOrder,
                isCheckedIconVisible = false,
                data = newOrder,
            )
        }
    }
    return listingChips
}

/** Chip data marker for the in-source browse Filter chip (opens the source filter sheet). */
object BrowseFilterChip

/** Chip data for a Mihon source-sort listing chip (Daily / Popular Today). */
data class SourceSortChip(val index: Int)
