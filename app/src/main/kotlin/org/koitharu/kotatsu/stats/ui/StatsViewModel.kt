package org.koitharu.kotatsu.stats.ui

import android.content.Context
import android.graphics.Bitmap
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.runInterruptible
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.stats.data.StatsRepository
import org.koitharu.kotatsu.stats.domain.ReadingStats
import org.koitharu.kotatsu.stats.domain.StatsPeriod
import java.io.File
import javax.inject.Inject

@HiltViewModel
class StatsViewModel @Inject constructor(
	@ApplicationContext private val context: Context,
	private val repository: StatsRepository,
	favouritesRepository: FavouritesRepository,
) : BaseViewModel() {

	val period = MutableStateFlow(StatsPeriod.ALL)
	val selectedCategories = MutableStateFlow<Set<Long>>(emptySet())
	val onActionDone = MutableEventFlow<ReversibleAction>()

	/** The rendered recap card in the cache, ready for the share sheet. */
	val onRecapReady = MutableEventFlow<File>()
	val favoriteCategories = favouritesRepository.observeCategories()

	val stats = MutableStateFlow(ReadingStats())

	init {
		launchJob(Dispatchers.Default) {
			combine(period, selectedCategories, ::Pair).collectLatest { (p, categories) ->
				stats.value = withLoading { repository.getStatsSnapshot(p, categories) }
			}
		}
	}

	fun toggleCategory(category: FavouriteCategory) {
		val snapshot = selectedCategories.value
		selectedCategories.value = if (category.id in snapshot) {
			snapshot - category.id
		} else {
			snapshot + category.id
		}
	}

	fun clearCategories() {
		selectedCategories.value = emptySet()
	}

	/**
	 * Renders the Reading Recap card for the period/filter currently on screen and hands the PNG
	 * to the activity to share. An empty period has nothing worth posting, so it says so instead.
	 */
	fun shareRecap() {
		val snapshot = stats.value
		if (snapshot.isEmpty) {
			onActionDone.call(ReversibleAction(R.string.reading_recap_empty, null))
			return
		}
		launchLoadingJob(Dispatchers.Default) {
			val bitmap = createReadingRecapBitmap(context, snapshot)
			val file = File(context.cacheDir, SHARE_DIR).apply { mkdirs() }
				.resolve("reading_recap_${System.currentTimeMillis()}.png")
			runInterruptible(Dispatchers.IO) {
				file.outputStream().use { output ->
					check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
				}
			}
			onRecapReady.call(file)
		}
	}

	fun clearStats() {
		launchLoadingJob(Dispatchers.Default) {
			repository.clearStats()
			stats.value = ReadingStats(period = period.value)
			onActionDone.call(ReversibleAction(R.string.stats_cleared, null))
		}
	}

	private companion object {

		const val SHARE_DIR = "shared_images"
	}
}
