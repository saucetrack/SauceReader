package org.koitharu.kotatsu.scrobbling.autotrack

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.autotrack.AutoTrackItem.Reason
import org.koitharu.kotatsu.scrobbling.bulk.retryOnRateLimit
import org.koitharu.kotatsu.scrobbling.bulk.toCandidate
import org.koitharu.kotatsu.scrobbling.common.data.TrackerRateLimitRegistry
import org.koitharu.kotatsu.scrobbling.common.domain.LinkScrobblerUseCase
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.TrackerCall
import org.koitharu.kotatsu.scrobbling.common.domain.isTitleMatch
import org.koitharu.kotatsu.scrobbling.common.domain.isTitleRelated
import org.koitharu.kotatsu.scrobbling.common.domain.normalizedTitle
import org.koitharu.kotatsu.scrobbling.common.domain.withoutBracketNotes
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaType
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.saucetrack.data.AmbiguousMatchException
import org.koitharu.kotatsu.scrobbling.saucetrack.domain.SauceTrackScrobbler
import java.util.concurrent.TimeUnit

/**
 * Drains the auto-track queue one item at a time, paced by the same per-tracker rate limiter
 * as bulk tracking, so adding a whole library (backup restore included) never floods a tracker
 * or blocks the UI. Only confident matches link; everything else parks in "needs your pick".
 */
@HiltWorker
class AutoTrackWorker @AssistedInject constructor(
	@Assisted context: Context,
	@Assisted params: WorkerParameters,
	private val store: AutoTrackStore,
	private val settings: AppSettings,
	private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val db: MangaDatabase,
	private val mangaDataRepository: MangaDataRepository,
	private val historyRepository: HistoryRepository,
	private val linkScrobblerUseCase: LinkScrobblerUseCase,
	private val rateLimits: TrackerRateLimitRegistry,
) : CoroutineWorker(context, params) {

	override suspend fun doWork(): Result {
		store.load()
		// One failing item (or one failing tracker) must not block the rest of the queue:
		// each item is attempted once per run, failures retry on the next run, and later
		// trackers still scan in this run.
		val attempted = HashSet<Pair<Long, Int>>()
		var hasRetryableFailure = false
		while (true) {
			val item = store.state.value.queue.firstOrNull {
				(it.mangaId to it.service) !in attempted
			} ?: return if (hasRetryableFailure) Result.retry() else Result.success()
			attempted += item.mangaId to item.service
			val service = ScrobblerService.entries.find { it.id == item.service }
			if (service == null || !settings.isAutoTrackOnFavouriteEnabled(service)) {
				// Opted out (or unknown tracker) since queueing: drop quietly.
				removeFromQueue(item)
				continue
			}
			val scrobbler = scrobblers.find { it.scrobblerService == service }
			if (scrobbler == null || !scrobbler.isEnabled) {
				// Signed out since queueing: park it where the user can finish it manually.
				park(item, Reason.FAILED, emptyList())
				continue
			}
			val outcome = runCatchingCancellable {
				rateLimits.withBulkMode(service) { process(scrobbler, item) }
			}.onFailure { it.printStackTraceDebug() }
			val failure = outcome.exceptionOrNull()
			if (failure == null) continue
			// Transient or tracker-stop failure: retry the head item with WorkManager backoff,
			// a bounded number of times, then park it instead of blocking the queue forever.
			val attempts = item.attempts + 1
			if (attempts >= MAX_ATTEMPTS) {
				park(item.copy(attempts = attempts), Reason.FAILED, emptyList())
				continue
			}
			hasRetryableFailure = true
			store.update { state ->
				state.copy(
					queue = state.queue.map {
						if (it.mangaId == item.mangaId && it.service == item.service) {
							it.copy(attempts = attempts)
						} else {
							it
						}
					},
				)
			}
			// Continue with the next item instead of returning retry immediately:
			// a MangaUpdates failure must not stall MyAnimeList items queued behind it.
		}
	}

	private suspend fun process(scrobbler: Scrobbler, item: AutoTrackItem) {
		val service = scrobbler.scrobblerService
		if (db.getScrobblingDao().find(service.id, item.mangaId) != null) {
			// Already tracked (manually or by an earlier run): nothing to do.
			removeFromQueue(item)
			clearNeedsPick(item)
			return
		}
		val manga = mangaDataRepository.findMangaById(item.mangaId, withChapters = true)
		if (manga == null) {
			removeFromQueue(item)
			return
		}
		val call = retryOnRateLimit()
		if (scrobbler is SauceTrackScrobbler) {
			processSauceTrack(scrobbler, manga, item, call)
		} else {
			processSearch(scrobbler, manga, item, call)
		}
	}

	/** SauceTracker: the server matcher decides (alt titles, phonetic, hints, learned aliases). */
	private suspend fun processSauceTrack(
		scrobbler: SauceTrackScrobbler,
		manga: Manga,
		item: AutoTrackItem,
		call: TrackerCall,
	) {
		var results = emptyList<ScrobblerManga>()
		call { results = scrobbler.findMangaWithHints(manga.title.withoutBracketNotes(), manga) }
		if (results.isEmpty()) {
			park(item, Reason.NOT_FOUND, emptyList())
			return
		}
		val (chapter, placeholder) = progressChapter(manga)
		var targetId = 0L
		try {
			call { targetId = scrobbler.bindByTitle(manga, chapter, placeholder) }
		} catch (e: AmbiguousMatchException) {
			park(item, Reason.AMBIGUOUS, e.candidates.take(MAX_CANDIDATES))
			return
		}
		link(scrobbler, manga, item, targetId, call)
	}

	/** MyAnimeList / MangaUpdates: only a single exact primary-title match links automatically. */
	private suspend fun processSearch(
		scrobbler: Scrobbler,
		manga: Manga,
		item: AutoTrackItem,
		call: TrackerCall,
	) {
		val names = (listOf(manga.title) + manga.altTitles)
			.map { it.withoutBracketNotes() }
			.filter { it.isNotBlank() }
			.distinct()
		// Merge searches across the title and alt titles until an exact match appears:
		// a first search returning only related entries must not hide the exact entry
		// an alt-title search would have found.
		var results = emptyList<ScrobblerManga>()
		for (query in names.take(3)) {
			var found = emptyList<ScrobblerManga>()
			call { found = scrobbler.findManga(query, 0, ScrobblerMangaType.MANGA) }
			results = (results + found).distinctBy { it.id }
			if (results.any { r -> names.any { isTitleMatch(it, r.primaryTitles) } }) break
		}
		val kinds = manga.tags.mapTo(HashSet()) { it.title.lowercase() }
		when (val decision = decideAutoMatch(names, manga.authors, results, kinds)) {
			is AutoMatchDecision.Confident -> {
				val otherId = db.getScrobblingDao()
					.findMangaIdByTarget(scrobbler.scrobblerService.id, decision.target.id)
				if (otherId != null && otherId != manga.id) {
					park(item, Reason.DUPLICATE, listOf(decision.target))
				} else {
					link(scrobbler, manga, item, decision.target.id, call)
				}
			}

			is AutoMatchDecision.NeedsPick -> park(item, decision.reason, decision.candidates)
		}
	}

	private suspend fun link(
		scrobbler: Scrobbler,
		manga: Manga,
		item: AutoTrackItem,
		targetId: Long,
		call: TrackerCall,
	) {
		// Planning when unread, real status/progress when read; existing tracker data wins.
		linkScrobblerUseCase(scrobbler, manga, targetId, call, isBulk = true)
		removeFromQueue(item)
		clearNeedsPick(item)
	}

	/** Real chapter from history, or placeholder 1 when nothing read yet. */
	private suspend fun progressChapter(manga: Manga): Pair<Int, Boolean> {
		val history = runCatchingCancellable { historyRepository.getOne(manga) }.getOrNull()
		val chapters = manga.chapters.orEmpty()
		val chapter = history?.let { h ->
			chapters.find { it.id == h.chapterId }?.let { ch ->
				if (ch.number > 0f) ch.number.toInt() else chapters.indexOf(ch) + 1
			}
		}
		return if (chapter != null && chapter > 0) chapter to false else 1 to true
	}

	private suspend fun park(item: AutoTrackItem, reason: Reason, candidates: List<ScrobblerManga>) {
		store.update { state ->
			state.copy(
				queue = state.queue.filterNot { it.mangaId == item.mangaId && it.service == item.service },
				needsPick = state.needsPick.filterNot {
					it.mangaId == item.mangaId && it.service == item.service
				} + item.copy(
					reason = reason,
					candidates = candidates.take(MAX_CANDIDATES).map { it.toCandidate() },
				),
			)
		}
	}

	private suspend fun removeFromQueue(item: AutoTrackItem) {
		store.update { state ->
			state.copy(
				queue = state.queue.filterNot { it.mangaId == item.mangaId && it.service == item.service },
			)
		}
	}

	private suspend fun clearNeedsPick(item: AutoTrackItem) {
		store.update { state ->
			state.copy(
				needsPick = state.needsPick.filterNot {
					it.mangaId == item.mangaId && it.service == item.service
				},
			)
		}
	}

	companion object {

		private const val NAME = "auto_track"
		private const val MAX_ATTEMPTS = 5
		private const val MAX_CANDIDATES = 8

		fun start(workManager: WorkManager) {
			val request = OneTimeWorkRequestBuilder<AutoTrackWorker>()
				.setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
				.setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
				.build()
			// APPEND_OR_REPLACE: a run already going keeps draining the shared queue, and the
			// appended run covers anything queued in the gap as it finishes. Sequential either way.
			workManager.enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
		}
	}
}

sealed interface AutoMatchDecision {

	data class Confident(val target: ScrobblerManga) : AutoMatchDecision

	data class NeedsPick(
		val reason: Reason,
		val candidates: List<ScrobblerManga>,
	) : AutoMatchDecision
}

/**
 * The auto-bind threshold for search-based trackers: exactly one result whose primary title
 * (not a loose synonym) equals the comic's title or an alt title, and no author conflict.
 * Anything else — close rivals, synonym-only hits, author mismatch, nothing related — is
 * left for the user. Never guesses.
 */
fun decideAutoMatch(
	names: List<String>,
	authors: Set<String>,
	results: List<ScrobblerManga>,
	kinds: Set<String> = emptySet(),
): AutoMatchDecision {
	val distinct = results.distinctBy { it.id }
	var exact = distinct.filter { r -> names.any { isTitleMatch(it, r.primaryTitles) } }
	// Several exact titles: the comic's format tag (manhwa/manhua/manga) breaks the tie
	// when exactly one exact entry has that kind (e.g. "Book Eater" manhwa 2021).
	if (exact.size > 1 && kinds.isNotEmpty()) {
		val byKind = exact.filter { it.kind?.lowercase() in kinds }
		if (byKind.size == 1) exact = byKind
	}
	val related = distinct.filter { r ->
		r in exact || isTitleRelated(names, r.titles + r.name)
	}
	return when {
		related.isEmpty() -> AutoMatchDecision.NeedsPick(Reason.NOT_FOUND, emptyList())
		exact.size != 1 -> AutoMatchDecision.NeedsPick(
			Reason.AMBIGUOUS,
			(exact + related).distinctBy { it.id }.take(8),
		)

		authorsConflict(authors, exact.single().author) -> AutoMatchDecision.NeedsPick(
			Reason.AMBIGUOUS,
			(exact + related).distinctBy { it.id }.take(8),
		)

		else -> AutoMatchDecision.Confident(exact.single())
	}
}

/** Both sides name an author and they share no name token: probably a different work. */
private fun authorsConflict(mangaAuthors: Set<String>, candidateAuthor: String?): Boolean {
	if (mangaAuthors.isEmpty() || candidateAuthor.isNullOrBlank()) return false
	val candidateTokens = candidateAuthor.normalizedTitle().split(' ').filter { it.length > 2 }.toSet()
	if (candidateTokens.isEmpty()) return false
	return mangaAuthors.none { author ->
		author.normalizedTitle().split(' ').any { it.length > 2 && it in candidateTokens }
	}
}
