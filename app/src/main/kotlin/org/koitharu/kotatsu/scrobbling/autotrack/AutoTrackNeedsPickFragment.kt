package org.koitharu.kotatsu.scrobbling.autotrack

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.main.ui.nav.rememberAnyDrawablePainter
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.bulk.BulkTrackCandidate
import org.koitharu.kotatsu.scrobbling.common.domain.LinkScrobblerUseCase
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.saucetrack.domain.SauceTrackScrobbler
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.DropSauceTheme
import javax.inject.Inject

/**
 * "Needs your pick": comics auto-track could not confidently match. Tap a candidate to track
 * it, search manually with the normal tracking sheet, or dismiss. Nothing here was guessed.
 */
@AndroidEntryPoint
class AutoTrackNeedsPickFragment : BaseComposeSettingsFragment(R.string.auto_track_needs_pick) {

	private val viewModel by viewModels<AutoTrackNeedsPickViewModel>()

	@Inject
	lateinit var imageLoader: ImageLoader

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View = ComposeView(requireContext()).apply {
		setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		setContent {
			DropSauceTheme {
				val items by viewModel.items.collectAsState()
				LaunchedEffect(Unit) {
					viewModel.onOpenSheet.collect { (manga, service) ->
						router.showScrobblingSelectorSheet(manga, service)
					}
				}
				LaunchedEffect(Unit) {
					viewModel.onError.collect { error ->
						Snackbar.make(
							this@apply,
							error.getDisplayMessage(resources),
							Snackbar.LENGTH_LONG,
						).show()
					}
				}
				NeedsPickScreen(
					items = items,
					imageLoader = imageLoader,
					onPickCandidate = viewModel::pickCandidate,
					onSearchManually = viewModel::searchManually,
					onDismiss = viewModel::dismiss,
				)
			}
		}
	}

	override fun onResume() {
		super.onResume()
		// A manual pick in the tracking sheet links outside this screen; drop finished rows.
		viewModel.reconcile()
	}
}

@Composable
private fun NeedsPickScreen(
	items: List<AutoTrackItem>,
	imageLoader: ImageLoader,
	onPickCandidate: (AutoTrackItem, BulkTrackCandidate) -> Unit,
	onSearchManually: (AutoTrackItem) -> Unit,
	onDismiss: (AutoTrackItem) -> Unit,
) {
	if (items.isEmpty()) {
		Column(
			modifier = Modifier.fillMaxSize().padding(24.dp),
			horizontalAlignment = Alignment.CenterHorizontally,
		) {
			Spacer(Modifier.height(48.dp))
			Text(
				text = stringResource(R.string.auto_track_needs_pick_empty),
				style = MaterialTheme.typography.bodyLarge,
			)
		}
		return
	}
	// Group by tracker first: the same comic can be missing on more than one service, and
	// each row must make that destination unmistakable before the user taps a candidate.
	val trackerOrder = listOf(
		ScrobblerService.SAUCETRACK,
		ScrobblerService.MANGAUPDATES,
		ScrobblerService.MAL,
	)
	val groupedItems = items.groupBy { item ->
		trackerOrder.find { it.id == item.service }
	}
	LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
		trackerOrder.forEach { service ->
			val serviceItems = groupedItems[service].orEmpty()
			if (serviceItems.isNotEmpty()) {
				item(key = "tracker-${service.id}") {
					TrackerGroupHeader(service, serviceItems.size)
					Spacer(Modifier.height(10.dp))
				}
				items(serviceItems, key = { it.mangaId to it.service }) { item ->
					NeedsPickRow(item, imageLoader, onPickCandidate, onSearchManually, onDismiss)
					Spacer(Modifier.height(12.dp))
				}
			}
		}
		// Defensive fallback for a stale/unknown service id in saved state.
		val unknownItems = groupedItems[null].orEmpty()
		if (unknownItems.isNotEmpty()) {
			item(key = "tracker-unknown") {
				TrackerGroupHeader(null, unknownItems.size)
				Spacer(Modifier.height(10.dp))
			}
			items(unknownItems, key = { it.mangaId to it.service }) { item ->
				NeedsPickRow(item, imageLoader, onPickCandidate, onSearchManually, onDismiss)
				Spacer(Modifier.height(12.dp))
			}
		}
	}
}

@Composable
private fun TrackerGroupHeader(service: ScrobblerService?, count: Int) {
	Row(
		modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		TrackerIcon(service, Modifier.size(24.dp))
		Spacer(Modifier.width(10.dp))
		Text(
			text = stringResource(
				R.string.auto_track_missing_on,
				service?.let { stringResource(it.titleResId) } ?: stringResource(R.string.unknown),
			),
			style = MaterialTheme.typography.titleMedium,
			modifier = Modifier.weight(1f),
		)
		Text(
			text = count.toString(),
			style = MaterialTheme.typography.labelLarge,
			color = MaterialTheme.colorScheme.onSurfaceVariant,
		)
	}
}

@Composable
private fun TrackerIcon(service: ScrobblerService?, modifier: Modifier = Modifier) {
	Icon(
		painter = rememberAnyDrawablePainter(service?.iconResId ?: R.drawable.ic_sync),
		contentDescription = null,
		// Full-colour bitmap logos (SauceTracker) must never be tinted into a silhouette.
		tint = if (service?.isBitmapIcon == true) {
			Color.Unspecified
		} else {
			MaterialTheme.colorScheme.onSurfaceVariant
		},
		modifier = modifier,
	)
}

@Composable
private fun TrackerBadge(service: ScrobblerService?) {
	Row(
		modifier = Modifier
			.clip(RoundedCornerShape(999.dp))
			.background(MaterialTheme.colorScheme.primaryContainer)
			.padding(horizontal = 10.dp, vertical = 5.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		TrackerIcon(service, Modifier.size(18.dp))
		Spacer(Modifier.width(7.dp))
		Text(
			text = service?.let { stringResource(it.titleResId) }
				?: stringResource(R.string.unknown),
			style = MaterialTheme.typography.labelLarge,
			color = MaterialTheme.colorScheme.onPrimaryContainer,
			maxLines = 1,
		)
	}
}

@Composable
private fun NeedsPickRow(
	item: AutoTrackItem,
	imageLoader: ImageLoader,
	onPickCandidate: (AutoTrackItem, BulkTrackCandidate) -> Unit,
	onSearchManually: (AutoTrackItem) -> Unit,
	onDismiss: (AutoTrackItem) -> Unit,
) {
	var expanded by remember(item.mangaId, item.service) { mutableStateOf(false) }
	val service = ScrobblerService.entries.find { it.id == item.service }
	Card(modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
		Column(modifier = Modifier.padding(12.dp)) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				AsyncImage(
					model = item.coverUrl,
					imageLoader = imageLoader,
					contentDescription = null,
					contentScale = ContentScale.Crop,
					placeholder = painterResource(R.drawable.ic_empty_common),
					error = painterResource(R.drawable.ic_empty_common),
					fallback = painterResource(R.drawable.ic_empty_common),
					modifier = Modifier.size(width = 44.dp, height = 62.dp),
				)
				Spacer(Modifier.width(12.dp))
				Column(modifier = Modifier.weight(1f)) {
					Text(
						text = item.title,
						style = MaterialTheme.typography.titleMedium,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis,
					)
					Spacer(Modifier.height(6.dp))
					TrackerBadge(service)
					Spacer(Modifier.height(6.dp))
					Text(
						text = stringResource(
							when (item.reason) {
								AutoTrackItem.Reason.AMBIGUOUS -> R.string.auto_track_reason_ambiguous
								AutoTrackItem.Reason.DUPLICATE -> R.string.auto_track_reason_duplicate
								AutoTrackItem.Reason.FAILED -> R.string.auto_track_reason_failed
								else -> R.string.auto_track_reason_not_found
							},
						),
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant,
					)
				}
			}
			if (expanded) {
				Spacer(Modifier.height(12.dp))
				Row(verticalAlignment = Alignment.CenterVertically) {
					TrackerIcon(service, Modifier.size(22.dp))
					Spacer(Modifier.width(8.dp))
					Text(
						text = stringResource(
							R.string.auto_track_track_on,
							service?.let { stringResource(it.titleResId) }
								?: stringResource(R.string.unknown),
						),
						style = MaterialTheme.typography.titleSmall,
					)
				}
				Spacer(Modifier.height(8.dp))
				if (item.candidates.isEmpty()) {
					Text(
						text = stringResource(R.string.auto_track_no_candidates),
						style = MaterialTheme.typography.bodyMedium,
					)
				} else {
					Text(
						text = stringResource(R.string.auto_track_pick_candidate),
						style = MaterialTheme.typography.bodyMedium,
					)
					item.candidates.forEach { candidate ->
						CandidateRow(candidate, imageLoader) { onPickCandidate(item, candidate) }
					}
				}
				Row(modifier = Modifier.fillMaxWidth()) {
					Button(onClick = { onSearchManually(item) }) {
						Text(
							if (service != null) {
								stringResource(
									R.string.auto_track_search_manually_on,
									stringResource(service.titleResId),
								)
							} else {
								stringResource(R.string.auto_track_search_manually)
							},
						)
					}
					Spacer(Modifier.width(8.dp))
					TextButton(onClick = { onDismiss(item) }) {
						Text(stringResource(R.string.auto_track_dismiss))
					}
				}
			}
		}
	}
}

@Composable
private fun CandidateRow(
	candidate: BulkTrackCandidate,
	imageLoader: ImageLoader,
	onClick: () -> Unit,
) {
	var model by remember(candidate.id) { mutableStateOf(candidate.cover) }
	Row(
		modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		AsyncImage(
			model = model,
			imageLoader = imageLoader,
			contentDescription = null,
			contentScale = ContentScale.Crop,
			placeholder = painterResource(R.drawable.ic_empty_common),
			error = painterResource(R.drawable.ic_empty_common),
			fallback = painterResource(R.drawable.ic_empty_common),
			onError = {
				// thumb -> full cover -> placeholder, never a broken tile
				if (model != candidate.coverFallback && candidate.coverFallback != null) {
					model = candidate.coverFallback
				}
			},
			modifier = Modifier.size(width = 36.dp, height = 50.dp),
		)
		Spacer(Modifier.width(10.dp))
		Column(modifier = Modifier.weight(1f)) {
			Text(
				text = candidate.name,
				style = MaterialTheme.typography.bodyLarge,
				maxLines = 2,
				overflow = TextOverflow.Ellipsis,
			)
			val details = listOfNotNull(
				candidate.author,
				candidate.kind,
				candidate.chapters?.let { stringResource(R.string.auto_track_chapters, it) },
				candidate.confidence?.let { stringResource(R.string.auto_track_match_percent, it) },
			).joinToString(" · ")
			if (details.isNotEmpty()) {
				Text(
					text = details,
					style = MaterialTheme.typography.bodySmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			}
		}
	}
}

@HiltViewModel
class AutoTrackNeedsPickViewModel @Inject constructor(
	private val store: AutoTrackStore,
	private val db: MangaDatabase,
	private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val mangaDataRepository: MangaDataRepository,
	private val historyRepository: HistoryRepository,
	private val linkScrobblerUseCase: LinkScrobblerUseCase,
) : ViewModel() {

	private val _items = MutableStateFlow<List<AutoTrackItem>>(emptyList())
	val items: StateFlow<List<AutoTrackItem>> = _items.asStateFlow()

	val onOpenSheet = kotlinx.coroutines.flow.MutableSharedFlow<Pair<Manga, ScrobblerService>>(
		extraBufferCapacity = 1,
	)
	val onError = kotlinx.coroutines.flow.MutableSharedFlow<Throwable>(extraBufferCapacity = 1)

	init {
		viewModelScope.launch {
			store.load()
			store.state.collect { _items.value = it.needsPick }
		}
	}

	fun reconcile() {
		viewModelScope.launch {
			store.load()
			val linked = store.state.value.needsPick.filter { item ->
				db.getScrobblingDao().find(item.service, item.mangaId) != null
			}
			if (linked.isNotEmpty()) {
				store.update { state ->
					state.copy(needsPick = state.needsPick - linked.toSet())
				}
			}
		}
	}

	fun pickCandidate(item: AutoTrackItem, candidate: BulkTrackCandidate) {
		viewModelScope.launch {
			runCatchingCancellable {
				val scrobbler = checkNotNull(
					scrobblers.find { it.scrobblerService.id == item.service && it.isEnabled },
				) { "Tracker is not signed in" }
				val manga = checkNotNull(
					mangaDataRepository.findMangaById(item.mangaId, withChapters = true),
				)
				linkScrobblerUseCase(scrobbler, manga, candidate.id, isBulk = true)
				if (scrobbler is SauceTrackScrobbler) {
					// Teach SauceTracker this title = chosen work (alias learning), best-effort
					val history = runCatchingCancellable { historyRepository.getOne(manga) }.getOrNull()
					val chapters = manga.chapters.orEmpty()
					val chapter = history?.let { h ->
						chapters.find { it.id == h.chapterId }?.let { ch ->
							if (ch.number > 0f) ch.number.toInt() else chapters.indexOf(ch) + 1
						}
					}
					runCatchingCancellable {
						scrobbler.confirmCandidate(
							manga,
							candidate.id,
							chapter?.takeIf { it > 0 } ?: 1,
							placeholderChapter = chapter == null || chapter <= 0,
						)
					}
				}
				remove(item)
			}.onFailure {
				it.printStackTraceDebug()
				onError.tryEmit(it)
			}
		}
	}

	fun searchManually(item: AutoTrackItem) {
		viewModelScope.launch {
			val service = ScrobblerService.entries.find { it.id == item.service } ?: return@launch
			val manga = mangaDataRepository.findMangaById(item.mangaId, withChapters = true)
			if (manga != null) {
				onOpenSheet.tryEmit(manga to service)
			}
		}
	}

	fun dismiss(item: AutoTrackItem) {
		viewModelScope.launch { remove(item) }
	}

	private suspend fun remove(item: AutoTrackItem) {
		store.update { state ->
			state.copy(
				needsPick = state.needsPick.filterNot {
					it.mangaId == item.mangaId && it.service == item.service
				},
			)
		}
	}
}
