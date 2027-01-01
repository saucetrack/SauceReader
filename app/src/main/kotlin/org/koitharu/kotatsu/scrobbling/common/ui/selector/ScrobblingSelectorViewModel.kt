package org.koitharu.kotatsu.scrobbling.common.ui.selector

import org.koitharu.kotatsu.scrobbling.bulk.BulkTrackItem
import org.koitharu.kotatsu.scrobbling.bulk.BulkTrackPicker
import org.koitharu.kotatsu.scrobbling.bulk.BulkTrackStore
import org.koitharu.kotatsu.scrobbling.bulk.toCandidate
import org.koitharu.kotatsu.scrobbling.common.domain.isTitleMatch
import org.koitharu.kotatsu.scrobbling.common.domain.withoutBracketNotes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.recyclerview.widget.RecyclerView.NO_ID
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.require
import org.koitharu.kotatsu.core.util.ext.requireValue
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.parsers.util.ifZero
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.common.domain.LinkScrobblerUseCase
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaType
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.scrobbling.autotrack.AutoTrackItem
import org.koitharu.kotatsu.scrobbling.autotrack.AutoTrackStore
import org.koitharu.kotatsu.scrobbling.common.ui.selector.model.ScrobblerHint
import org.koitharu.kotatsu.scrobbling.saucetrack.data.AmbiguousMatchException
import org.koitharu.kotatsu.scrobbling.saucetrack.domain.SauceTrackScrobbler
import javax.inject.Inject

@HiltViewModel
class ScrobblingSelectorViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val linkScrobblerUseCase: LinkScrobblerUseCase,
	private val bulkStore: BulkTrackStore,
	private val bulkPicker: BulkTrackPicker,
	private val historyRepository: HistoryRepository,
	private val autoTrackStore: AutoTrackStore,
) : BaseViewModel() {

	val manga = savedStateHandle.require<ParcelableManga>(AppRouter.KEY_MANGA).manga

	/** Opened from Link your library: one tracker, its saved results, and the pick goes back to that list. */
	val isBulkPick = savedStateHandle.get<Boolean>(AppRouter.KEY_BULK_PICK) == true

	/** Opened from Needs your pick: all tracker tabs, saved candidates, clear-on-link. */
	val isNeedsPick = savedStateHandle.get<Boolean>(AppRouter.KEY_NEEDS_PICK) == true
	private val bulkService = savedStateHandle.get<Int>(AppRouter.KEY_ID)

	val availableScrobblers = scrobblers.filter {
		it.isEnabled && (!isBulkPick || it.scrobblerService.id == bulkService)
	}

	val selectedScrobblerIndex = MutableStateFlow(0)

	/** Linking a novel should not open on a page of comics, so the source decides the initial tab. */
	private val initialTypeIndex =
		ScrobblerMangaType.MANGA.ordinal // comics-only
	val selectedTypeIndex = MutableStateFlow(initialTypeIndex)

	private val scrobblerMangaList = MutableStateFlow<List<ScrobblerManga>>(emptyList())
	private val hasNextPage = MutableStateFlow(true)
	private val listError = MutableStateFlow<Throwable?>(null)
	private var loadingJob: Job? = null
	private var doneJob: Job? = null
	private var initJob: Job? = null

	private val currentScrobbler: Scrobbler
		get() = availableScrobblers[selectedScrobblerIndex.requireValue()]

	private val currentType: ScrobblerMangaType
		get() = ScrobblerMangaType.entries[selectedTypeIndex.requireValue()]

	val content: StateFlow<List<ListModel>> = combine(
		scrobblerMangaList,
		listError,
		hasNextPage,
	) { list, error, isHasNextPage ->
		if (list.isNotEmpty()) {
			if (isHasNextPage) {
				list + LoadingFooter()
			} else {
				list
			}
		} else {
			listOf(
				when {
					error != null -> errorHint(error)
					isHasNextPage -> LoadingFooter()
					else -> emptyResultsHint()
				},
			)
		}
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState))

	val selectedItemId = MutableStateFlow(NO_ID)
	val onClose = MutableEventFlow<Unit>()
	val onSummary = MutableEventFlow<String>()
	val onAmbiguous = MutableEventFlow<Unit>()

	/**
	 * Batch tracking: picks staged per tracker (service id -> target id) while swiping between
	 * tracker tabs. Nothing is saved until Done, which links every staged tracker in one go.
	 * Trackers left unselected are untouched; an already-linked entry stays as it is unless a
	 * different entry is picked for that tracker.
	 */
	private val stagedSelections = LinkedHashMap<Int, Long>()
	private val linkedTargetIds = HashMap<Int, Long>()
	private val searchQuery = MutableStateFlow(manga.title)

	val isEmpty: Boolean
		get() = scrobblerMangaList.value.isEmpty()

	init {
		initialize()
	}

	fun search(query: String) {
		loadingJob?.cancel()
		searchQuery.value = query
		loadList(append = false)
	}

	fun selectItem(id: Long) {
		if (doneJob?.isActive == true) {
			return
		}
		selectedItemId.value = id
		selectedManga = scrobblerMangaList.value.find { it.id == id }
		if (!isBulkPick) {
			stagedSelections[currentScrobbler.scrobblerService.id] = id
		}
	}

	/** Kept apart from the list, since a new search can replace the list after the pick. */
	private var selectedManga: ScrobblerManga? = null

	fun loadNextPage() {
		if (scrobblerMangaList.value.isNotEmpty() && hasNextPage.value) {
			loadList(append = true)
		}
	}

	fun retry() {
		loadingJob?.cancel()
		hasNextPage.value = true
		scrobblerMangaList.value = emptyList()
		loadList(append = false)
	}

	private fun loadList(append: Boolean) {
		if (loadingJob?.isActive == true) {
			return
		}
		loadingJob = launchJob(Dispatchers.Default) {
			listError.value = null
			val offset = if (append) scrobblerMangaList.value.size else 0
			runCatchingCancellable {
				val scrobbler = currentScrobbler
				if (scrobbler is SauceTrackScrobbler && offset == 0) {
					// SauceTracker matcher hints: author / chapter count / synopsis from the source entry
					scrobbler.findMangaWithHints(checkNotNull(searchQuery.value), manga)
				} else {
					scrobbler.findManga(checkNotNull(searchQuery.value), offset, currentType)
				}
			}.onSuccess { list ->
				val newList = (if (append) {
					scrobblerMangaList.value + list
				} else {
					// Keep exact primary title matches at the top above loose synonym/search hits
					list.sortedByDescending { it.isBestMatch }
				}).distinctBy { x -> x.id }
				val changed = newList != scrobblerMangaList.value
				scrobblerMangaList.value = newList
				hasNextPage.value = changed && newList.isNotEmpty()
			}.onFailure { error ->
				error.printStackTraceDebug()
				hasNextPage.value = false
				listError.value = error
			}
		}
	}

	fun onDoneClick() {
		if (doneJob?.isActive == true) {
			return
		}
		val targetId = selectedItemId.value
		if (targetId == NO_ID) {
			val scrobbler = currentScrobbler
			if (scrobbler is SauceTrackScrobbler && !isBulkPick &&
				stagedSelections[scrobbler.scrobblerService.id] == null
			) {
				// No manual pick: let the SauceTracker matcher bind by title+hints.
				// Ambiguous -> candidates become the picker instead of failing.
				doneJob = launchLoadingJob(Dispatchers.Default) {
					val (chapter, placeholder) = progressChapter()
					runCatchingCancellable { scrobbler.bindByTitle(manga, chapter, placeholder) }
						.onSuccess { boundId ->
							stagedSelections[scrobbler.scrobblerService.id] = boundId
							selectedItemId.value = boundId
							linkStaged()
						}
						.onFailure { error ->
							if (error is AmbiguousMatchException) {
								scrobblerMangaList.value = error.candidates
								hasNextPage.value = false
								listError.value = null
								onAmbiguous.call(Unit)
							} else {
								error.printStackTraceDebug()
								listError.value = error
								scrobblerMangaList.value = emptyList()
							}
						}
				}
				return
			}
			if (stagedSelections.isEmpty()) {
				onClose.call(Unit)
				return
			}
		}
		if (isBulkPick) {
			val chosen = selectedManga?.takeIf { it.id == targetId }
				?: scrobblerMangaList.value.find { it.id == targetId }
				?: return
			doneJob = launchLoadingJob(Dispatchers.Default) {
				bulkPicker.pick(manga.id, chosen.toCandidate())
				(currentScrobbler as? SauceTrackScrobbler)?.let { scrobbler ->
					val (chapter, placeholder) = progressChapter()
					runCatchingCancellable {
						scrobbler.confirmCandidate(manga, chosen.id, chapter, placeholder)
					}
				}
				onClose.call(Unit)
			}
			return
		}
		// Stage the visible pick too, then link every staged tracker together. A tracker whose
		// staged pick is the entry already linked is left untouched.
		if (targetId != NO_ID) {
			stagedSelections[currentScrobbler.scrobblerService.id] = targetId
		}
		doneJob = launchLoadingJob(Dispatchers.Default) { linkStaged() }
	}

	private suspend fun linkStaged() {
		if (isNeedsPick) {
			// Already linked (staged pick equals the existing link): no longer needs a pick.
			clearNeedsPick(
				stagedSelections.entries
					.filter { (serviceId, stagedId) -> linkedTargetIds[serviceId] == stagedId }
					.map { it.key },
			)
		}
		val staged = stagedSelections.entries
			.filter { (serviceId, stagedId) -> linkedTargetIds[serviceId] != stagedId }
			.mapNotNull { (serviceId, stagedId) ->
				availableScrobblers.find { it.scrobblerService.id == serviceId }
					?.let { it to stagedId }
			}
		if (staged.isEmpty()) {
			onClose.call(Unit)
			return
		}
		run {
			val results = staged.map { (scrobbler, stagedId) ->
				val name = scrobbler.scrobblerService.titleResId
				runCatchingCancellable {
					linkScrobblerUseCase(scrobbler, manga, stagedId)
					if (scrobbler is SauceTrackScrobbler) {
						// Teach SauceTracker this title = chosen work (alias learning), best-effort
						val (chapter, placeholder) = progressChapter()
						runCatchingCancellable {
							scrobbler.confirmCandidate(manga, stagedId, chapter, placeholder)
						}
					}
				}
					.fold(
						onSuccess = { Triple(name, true, "") },
						onFailure = { error ->
							error.printStackTraceDebug()
							Triple(name, false, failureReason(error))
						},
					)
			}
			if (isNeedsPick) {
				// Only trackers that actually linked clear; failures stay in Needs your pick.
				clearNeedsPick(
					staged.zip(results)
						.filter { (_, result) -> result.second }
						.map { (pair, _) -> pair.first.scrobblerService.id },
				)
			}
			// "nameResId:1|nameResId:0:reason" — the sheet resolves names and wording.
			onSummary.call(results.joinToString("|") { (nameRes, ok, reason) ->
				"$nameRes:${if (ok) 1 else 0}:$reason"
			})
			onClose.call(Unit)
		}
	}

	/** Short reason code so the summary can say why, not just "failed". */
	private fun failureReason(error: Throwable): String {
		val text = generateSequence(error) { it.cause }
			.joinToString(" ") { "${it.javaClass.simpleName} ${it.message.orEmpty()}" }
			.lowercase()
		return when {
			"401" in text || "403" in text || "unauthorized" in text || "invalid_api_key" in text ||
				"revoked" in text || "not signed in" in text || "sign in" in text -> "auth"
			"404" in text || "not_found" in text || "not found" in text || "title_not_found" in text -> "notfound"
			"timeout" in text || "unable to resolve" in text || "failed to connect" in text ||
				"network" in text || "ioexception" in text -> "network"
			else -> "error"
		}
	}

	/** Real chapter from history, or placeholder 1 when nothing read yet. */
	private suspend fun progressChapter(): Pair<Int, Boolean> {
		val history = runCatchingCancellable { historyRepository.getOne(manga) }.getOrNull()
		val chapters = manga.chapters.orEmpty()
		val chapter = history?.let { h ->
			chapters.find { it.id == h.chapterId }?.let { ch ->
				if (ch.number > 0f) ch.number.toInt() else chapters.indexOf(ch) + 1
			}
		}
		return if (chapter != null && chapter > 0) chapter to false else 1 to true
	}

	fun setScrobblerIndex(index: Int) {
		if (index == selectedScrobblerIndex.value || index !in availableScrobblers.indices) return
		selectedScrobblerIndex.value = index
		initialize()
	}

	fun setTypeIndex(index: Int) {
		if (index == selectedTypeIndex.value || index !in ScrobblerMangaType.entries.indices) return
		selectedTypeIndex.value = index
		initialize()
	}

	private fun initialize() {
		initJob?.cancel()
		loadingJob?.cancel()
		hasNextPage.value = true
		scrobblerMangaList.value = emptyList()
		initJob = launchJob(Dispatchers.Default) {
			if (showSavedResults()) return@launchJob
			if (showNeedsPickCandidates()) return@launchJob
			try {
				val serviceId = currentScrobbler.scrobblerService.id
				val info = currentScrobbler.getScrobblingInfoOrNull(manga.id)
				if (info != null) {
					linkedTargetIds[serviceId] = info.targetId
				}
				selectedItemId.value = stagedSelections[serviceId]
					?: info?.targetId
					?: NO_ID
			} finally {
				loadList(append = false)
			}
		}
	}

	/**
	 * Link your library already searched this title, so its results show at once without asking the
	 * tracker again. Scrolling to the end still loads more from the tracker.
	 */
	private suspend fun showSavedResults(): Boolean {
		if (!isBulkPick || selectedTypeIndex.value != initialTypeIndex) return false
		bulkStore.load()
		val saved = bulkStore.state.value.items.find { it.mangaId == manga.id }
		if (saved == null || saved.candidates.isEmpty()) return false
		val cleanTitle = manga.title.withoutBracketNotes()
		val mapped = saved.candidates.map {
			ScrobblerManga(
				id = it.id,
				name = it.name,
				altName = null,
				cover = it.cover,
				url = it.url,
				isBestMatch = it.isBestMatch || isTitleMatch(cleanTitle, listOf(it.name)),
				kind = it.kind,
				year = it.year,
				chapters = it.chapters,
				author = it.author,
				confidence = it.confidence,
				coverFallback = it.coverFallback,
			)
		}
		val isPickedOrLinked = saved.isChecked || saved.link == BulkTrackItem.LinkState.LINKED
		scrobblerMangaList.value = if (isPickedOrLinked) {
			mapped
		} else {
			mapped.sortedByDescending { it.isBestMatch }
		}
		hasNextPage.value = true
		if (isPickedOrLinked) {
			selectedItemId.value = saved.candidates.first().id
		}
		return true
	}

	/**
	 * Needs your pick already searched this comic: its saved candidates show on their tracker
	 * tab at once. A lone candidate is pre-staged (still only saved on Done); several rivals
	 * are shown unselected, because choosing between them is exactly the user's pick.
	 * Scrolling/searching still loads fresh tracker results.
	 */
	private suspend fun showNeedsPickCandidates(): Boolean {
		if (!isNeedsPick || selectedTypeIndex.value != initialTypeIndex) return false
		autoTrackStore.load()
		val serviceId = currentScrobbler.scrobblerService.id
		val item = autoTrackStore.state.value.needsPick
			.find { it.mangaId == manga.id && it.service == serviceId }
			?: return false
		// Pre-stage a lone, non-duplicate candidate for every missing tracker, not just this tab.
		for (missing in autoTrackStore.state.value.needsPick.filter { it.mangaId == manga.id }) {
			val lone = missing.candidates.singleOrNull()
			if (lone != null && missing.reason != AutoTrackItem.Reason.DUPLICATE &&
				missing.service !in stagedSelections
			) {
				stagedSelections[missing.service] = lone.id
			}
		}
		if (item.candidates.isEmpty()) return false
		val info = currentScrobbler.getScrobblingInfoOrNull(manga.id)
		if (info != null) {
			linkedTargetIds[serviceId] = info.targetId
		}
		selectedItemId.value = stagedSelections[serviceId] ?: info?.targetId ?: NO_ID
		val cleanTitle = manga.title.withoutBracketNotes()
		scrobblerMangaList.value = item.candidates.map {
			ScrobblerManga(
				id = it.id,
				name = it.name,
				altName = null,
				cover = it.cover,
				url = it.url,
				isBestMatch = it.isBestMatch || isTitleMatch(cleanTitle, listOf(it.name)),
				kind = it.kind,
				year = it.year,
				chapters = it.chapters,
				author = it.author,
				confidence = it.confidence,
				coverFallback = it.coverFallback,
			)
		}
		hasNextPage.value = true
		return true
	}

	private suspend fun clearNeedsPick(serviceIds: Collection<Int>) {
		if (serviceIds.isEmpty()) return
		autoTrackStore.load()
		autoTrackStore.update { state ->
			state.copy(
				needsPick = state.needsPick.filterNot {
					it.mangaId == manga.id && it.service in serviceIds
				},
			)
		}
	}

	private fun emptyResultsHint() = ScrobblerHint(
		icon = R.drawable.ic_empty_history,
		textPrimary = R.string.nothing_found,
		textSecondary = R.string.text_search_holder_secondary,
		error = null,
		actionStringRes = R.string.search,
	)

	private fun errorHint(e: Throwable): ScrobblerHint {
		val resolveAction = ExceptionResolver.getResolveStringId(e)
		return ScrobblerHint(
			icon = R.drawable.ic_error_large,
			textPrimary = R.string.error_occurred,
			error = e,
			textSecondary = if (resolveAction == 0) 0 else R.string.try_again,
			actionStringRes = resolveAction.ifZero { R.string.try_again },
		)
	}
}
