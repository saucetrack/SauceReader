package org.koitharu.kotatsu.scrobbling.sync

import dagger.Reusable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.autotrack.AutoTrackItem
import org.koitharu.kotatsu.scrobbling.autotrack.AutoTrackStore
import org.koitharu.kotatsu.scrobbling.bulk.BulkTrackCandidate
import org.koitharu.kotatsu.scrobbling.common.domain.LinkScrobblerUseCase
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.findRemoteProgressIndex
import org.koitharu.kotatsu.scrobbling.common.domain.isTitleMatch
import org.koitharu.kotatsu.scrobbling.common.domain.isTitleRelated
import org.koitharu.kotatsu.scrobbling.common.domain.isTrackerStopError
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceListEntry
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceSeriesInfo
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceTrackerExtraApi
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.domain.SearchV2Helper
import javax.inject.Inject

data class TrackerSyncResult(
	val total: Int,
	val refreshed: Int,
	val updated: Int,
	val failed: Int,
)

data class SauceImportResult(
	val imported: Int,
	val needsPick: Int,
	val notFound: Int,
	val alreadyHere: Int,
	val remaining: Int,
)

/**
 * Two-way tracker sync and SauceTracker library import (Services settings).
 *
 * Sync covers every connected tracker (SauceTracker, MangaUpdates, MyAnimeList, Comick): each linked
 * title is refreshed from the tracker (status, score, chapter), local progress only ever
 * advances to the tracker's chapter, and a local chapter ahead of the tracker is pushed up.
 * Nothing is ever moved backwards on either side.
 *
 * Import is SauceTracker-only for now: it is the one tracker whose list API the app can read
 * back with work ids. MangaUpdates/MyAnimeList list import is deferred until their list
 * endpoints are wired into their repositories.
 */
@Reusable
class TrackerSyncImport @Inject constructor(
	private val db: MangaDatabase,
	private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val mangaDataRepository: MangaDataRepository,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val historyRepository: HistoryRepository,
	private val favouritesRepository: FavouritesRepository,
	private val sourcesRepository: MangaSourcesRepository,
	private val searchHelperFactory: SearchV2Helper.Factory,
	private val sauceApi: SauceTrackerExtraApi,
	private val autoTrackStore: AutoTrackStore,
	private val linkScrobblerUseCase: LinkScrobblerUseCase,
) {

	suspend fun syncTrackers(onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): TrackerSyncResult =
		withContext(Dispatchers.IO) {
			val enabled = scrobblers.filter { it.isEnabled }
			val linked = enabled.associateWith { db.getScrobblingDao().findAllOf(it.scrobblerService.id) }
			val total = linked.values.sumOf { it.size }
			var done = 0
			var refreshed = 0
			var updated = 0
			var failed = 0
			for ((scrobbler, entities) in linked) {
				for ((index, entity) in entities.withIndex()) {
					val outcome = runCatchingCancellable {
						syncOne(scrobbler, entity.mangaId, entity.chapter)
					}.onFailure { it.printStackTraceDebug() }
					done++
					onProgress(done, total)
					if (outcome.isSuccess) {
						refreshed++
						if (outcome.getOrThrow()) updated++
					} else {
						failed++
						// Rate limit / expired auth / Cloudflare: stop poking this tracker,
						// the rest of its titles would only fail the same way.
						if (outcome.exceptionOrNull()?.isTrackerStopError() == true) {
							failed += entities.size - index - 1
							done += entities.size - index - 1
							onProgress(done, total)
							break
						}
					}
				}
			}
			TrackerSyncResult(total = total, refreshed = refreshed, updated = updated, failed = failed)
		}

	/** @return true when local or remote progress actually moved. */
	private suspend fun syncOne(scrobbler: Scrobbler, mangaId: Long, previousChapter: Int): Boolean {
		// Status, score and chapter are stored by the refresh itself.
		val remote = scrobbler.refreshScrobblingOrNull(mangaId) ?: return false
		val manga = mangaDataRepository.findMangaById(mangaId, withChapters = true) ?: return false
		if (manga.chapters.isNullOrEmpty()) {
			// No cached chapters to place progress against; status/score still refreshed.
			return remote.chapter != previousChapter
		}
		val history = historyRepository.getOne(manga)
		val localChapter = localChapterNumber(manga, history?.chapterId)
		return when {
			remote.chapter > localChapter && !scrobbler.isNotStarted(remote.status) ->
				advanceLocal(manga, remote.chapter)

			localChapter > remote.chapter && history != null -> {
				scrobbler.scrobble(manga, history.chapterId)
				true
			}

			else -> remote.chapter != previousChapter
		}
	}

	suspend fun importFromSauceTracker(
		onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
	): SauceImportResult = withContext(Dispatchers.IO) {
		val scrobbler = scrobblers.firstOrNull {
			it.scrobblerService == ScrobblerService.SAUCETRACK && it.isEnabled
		} ?: error("SauceTracker is not connected")
		val entries = sauceApi.fetchList()
		val linkedWorkIds = db.getScrobblingDao()
			.findAllOf(ScrobblerService.SAUCETRACK.id)
			.mapNotNullTo(HashSet()) { sauceApi.workIdFor(it.targetId) }
		val pending = entries.filter { it.workId !in linkedWorkIds }
		val batch = pending.take(MAX_IMPORT_PER_RUN)
		var imported = 0
		var needsPick = 0
		var notFound = 0
		for ((index, entry) in batch.withIndex()) {
			onProgress(index, batch.size)
			val outcome = runCatchingCancellable { importOne(scrobbler, entry) }
				.onFailure { it.printStackTraceDebug() }
				.getOrDefault(ImportOutcome.NOT_FOUND)
			when (outcome) {
				ImportOutcome.IMPORTED -> imported++
				ImportOutcome.NEEDS_PICK -> needsPick++
				ImportOutcome.NOT_FOUND -> notFound++
			}
		}
		onProgress(batch.size, batch.size)
		SauceImportResult(
			imported = imported,
			needsPick = needsPick,
			notFound = notFound,
			alreadyHere = entries.size - pending.size,
			remaining = pending.size - batch.size,
		)
	}

	private enum class ImportOutcome { IMPORTED, NEEDS_PICK, NOT_FOUND }

	private suspend fun importOne(scrobbler: Scrobbler, entry: SauceListEntry): ImportOutcome {
		val series = sauceApi.series(entry.workId) ?: return ImportOutcome.NOT_FOUND
		val targetId = sauceApi.targetIdFor(entry.workId)
		val names = listOf(series.title) + series.altTitles

		// Already in the library under an exact title: favourite + link, no source search.
		val libraryMatch = (favouritesRepository.search(series.title, SearchKind.TITLE, 20) +
			historyRepository.search(series.title, SearchKind.TITLE, 20))
			.distinctBy { it.id }
			.firstOrNull { manga -> names.any { isTitleMatch(it, listOf(manga.title) + manga.altTitles) } }
		if (libraryMatch != null) {
			return linkImported(scrobbler, libraryMatch, entry, series, targetId)
		}

		// Search installed comic sources in the user's own source order. An exact title with
		// no author conflict is confident; related-only or author-conflicting hits park in
		// Needs your pick instead of guessing.
		var unsure: Manga? = null
		val sources = sourcesRepository.getEnabledSources()
			.filterNot { it.isNovelSource }
			.take(MAX_IMPORT_SOURCES)
		for (source in sources) {
			val results = withTimeoutOrNull(SOURCE_SEARCH_TIMEOUT_MS) {
				runCatchingCancellable {
					searchHelperFactory.create(source).invoke(series.title, SearchKind.TITLE)?.manga
				}.getOrNull()
			}.orEmpty()
			val exact = results.filter { manga ->
				names.any { isTitleMatch(it, listOf(manga.title) + manga.altTitles) }
			}
			val confident = exact.firstOrNull { !authorsConflict(series.authors, it.authors) }
			if (confident != null) {
				return linkImported(scrobbler, confident, entry, series, targetId)
			}
			if (unsure == null) {
				unsure = exact.firstOrNull()
					?: results.firstOrNull { manga ->
						isTitleRelated(names, listOf(manga.title) + manga.altTitles)
					}
			}
		}
		val candidate = unsure ?: return ImportOutcome.NOT_FOUND
		parkNeedsPick(candidate, series, targetId)
		return ImportOutcome.NEEDS_PICK
	}

	private suspend fun linkImported(
		scrobbler: Scrobbler,
		manga: Manga,
		entry: SauceListEntry,
		series: SauceSeriesInfo,
		targetId: Long,
	): ImportOutcome {
		val otherId = db.getScrobblingDao()
			.findMangaIdByTarget(ScrobblerService.SAUCETRACK.id, targetId)
		if (otherId != null && otherId != manga.id) {
			parkNeedsPick(manga, series, targetId)
			return ImportOutcome.NEEDS_PICK
		}
		if (!favouritesRepository.isFavorite(manga.id)) {
			favouritesRepository.addToCategory(favouritesRepository.defaultCategoryId, listOf(manga))
		}
		if (db.getScrobblingDao().find(ScrobblerService.SAUCETRACK.id, manga.id) == null) {
			val created = linkScrobblerUseCase(scrobbler, manga, targetId, isBulk = true)
			if (created) {
				// The entry vanished between list and link: write the imported state back.
				runCatchingCancellable {
					scrobbler.updateScrobblingInfo(
						mangaId = manga.id,
						rating = ((entry.score ?: 0.0) / 10.0).toFloat().coerceIn(0f, 1f),
						status = statusOf(entry.status),
						comment = null,
					)
				}.onFailure { it.printStackTraceDebug() }
			}
		}
		// Pull status/score/chapter as stored on SauceTracker, then advance local progress.
		runCatchingCancellable { scrobbler.refreshScrobblingOrNull(manga.id) }
			.onFailure { it.printStackTraceDebug() }
		if (entry.progress > 0) {
			val withChapters = manga.takeUnless { it.chapters.isNullOrEmpty() }
				?: runCatchingCancellable {
					mangaRepositoryFactory.create(manga.source).getDetails(manga)
				}.onFailure { it.printStackTraceDebug() }.getOrNull()
			if (withChapters != null && !withChapters.chapters.isNullOrEmpty()) {
				advanceLocal(withChapters, entry.progress)
			}
		}
		return ImportOutcome.IMPORTED
	}

	/**
	 * Parks an unsure import in the existing Needs your pick list: the candidate source copy is
	 * favourited and the SauceTracker entry is the candidate to confirm. Parked before the
	 * favourite add so auto-track-on-favourite does not queue (and possibly auto-link) it.
	 */
	private suspend fun parkNeedsPick(manga: Manga, series: SauceSeriesInfo, targetId: Long) {
		autoTrackStore.update { state ->
			val item = AutoTrackItem(
				mangaId = manga.id,
				service = ScrobblerService.SAUCETRACK.id,
				title = manga.title,
				coverUrl = manga.coverUrl,
				candidates = listOf(
					BulkTrackCandidate(
						id = targetId,
						name = series.title,
						cover = series.coverUrl,
						url = sauceApi.seriesUrl(series.workId),
						kind = series.subtype,
						chapters = series.chapters,
						author = series.authors.firstOrNull(),
					),
				),
				reason = AutoTrackItem.Reason.AMBIGUOUS,
			)
			state.copy(
				needsPick = state.needsPick.filterNot {
					it.mangaId == manga.id && it.service == ScrobblerService.SAUCETRACK.id
				} + item,
			)
		}
		if (!favouritesRepository.isFavorite(manga.id)) {
			favouritesRepository.addToCategory(favouritesRepository.defaultCategoryId, listOf(manga))
		}
	}

	/** Advance-only: history moves to [remoteChapter] when that is ahead, never backwards. */
	private suspend fun advanceLocal(manga: Manga, remoteChapter: Int): Boolean {
		val chapters = branchChapters(manga)
		if (chapters.isEmpty()) return false
		val targetIndex = findRemoteProgressIndex(chapters, remoteChapter)
		if (targetIndex < 0) return false
		return historyRepository.advanceFromTracking(manga, chapters, targetIndex)
	}

	/** The branch local history sits on, else the largest branch. */
	private suspend fun branchChapters(manga: Manga): List<MangaChapter> {
		val all = manga.chapters.orEmpty()
		if (all.isEmpty()) return emptyList()
		val history = historyRepository.getOne(manga)
		val branch = history?.let { h -> all.firstOrNull { it.id == h.chapterId }?.branch }
			?: all.groupBy { it.branch }.maxByOrNull { it.value.size }?.key
		return manga.getChapters(branch)
	}

	private fun localChapterNumber(manga: Manga, chapterId: Long?): Int {
		if (chapterId == null) return 0
		val all = manga.chapters.orEmpty()
		val chapter = all.firstOrNull { it.id == chapterId } ?: return 0
		if (chapter.number > 0f) return chapter.number.toInt()
		val branch = manga.getChapters(chapter.branch)
		return branch.indexOfFirst { it.id == chapterId } + 1
	}

	private fun authorsConflict(seriesAuthors: List<String>, mangaAuthors: Set<String>): Boolean {
		if (seriesAuthors.isEmpty() || mangaAuthors.isEmpty()) return false
		fun tokens(names: Collection<String>) = names
			.flatMap { it.lowercase().split(Regex("[^\\p{L}\\p{N}]+")) }
			.filter { it.length > 2 }
			.toSet()
		val seriesTokens = tokens(seriesAuthors)
		return seriesTokens.isNotEmpty() && tokens(mangaAuthors).none { it in seriesTokens }
	}

	private fun statusOf(status: String?): ScrobblingStatus = when (status) {
		"current" -> ScrobblingStatus.READING
		"repeating" -> ScrobblingStatus.RE_READING
		"completed" -> ScrobblingStatus.COMPLETED
		"paused" -> ScrobblingStatus.ON_HOLD
		"dropped" -> ScrobblingStatus.DROPPED
		else -> ScrobblingStatus.PLANNED
	}

	private companion object {
		/** Large lists import in batches so one tap never searches sources for an hour. */
		const val MAX_IMPORT_PER_RUN = 100
		const val MAX_IMPORT_SOURCES = 15
		const val SOURCE_SEARCH_TIMEOUT_MS = 20_000L
	}
}
