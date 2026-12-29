package org.koitharu.kotatsu.scrobbling.autotrack

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.flow.MutableSharedFlow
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
import org.koitharu.kotatsu.main.ui.nav.rememberAnyDrawablePainter
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.DropSauceTheme
import javax.inject.Inject

/**
 * "Needs your pick": one row per comic auto-track could not confidently match, however many
 * trackers are missing it. The highlighted tracker chips say exactly where it is still
 * missing; tapping the row opens the normal multi-tracker sheet (tracker tabs + Done), with
 * any saved candidates shown on their tracker tab. Nothing here was guessed.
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
						router.showScrobblingSelectorSheet(
							manga = manga,
							scrobblerService = service,
							isNeedsPick = true,
						)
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
					onOpenComic = viewModel::openComic,
					onDismissComic = viewModel::dismissComic,
				)
			}
		}
	}

	override fun onResume() {
		super.onResume()
		// Picks in the tracking sheet link outside this screen; drop finished tracker entries.
		// A comic row remains while any of its trackers is still unlinked.
		viewModel.reconcile()
	}
}

private val trackerOrder = listOf(
	ScrobblerService.SAUCETRACK,
	ScrobblerService.MANGAUPDATES,
	ScrobblerService.MAL,
)

@Composable
private fun NeedsPickScreen(
	items: List<AutoTrackItem>,
	imageLoader: ImageLoader,
	onOpenComic: (Long, ScrobblerService?) -> Unit,
	onDismissComic: (Long) -> Unit,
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
	// One row per comic, even when several trackers failed to match it.
	val comics = items.groupBy { it.mangaId }.values.toList()
	LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
		items(comics, key = { it.first().mangaId }) { comicItems ->
			NeedsPickRow(
				items = comicItems,
				imageLoader = imageLoader,
				onOpen = { service -> onOpenComic(comicItems.first().mangaId, service) },
				onDismiss = { onDismissComic(comicItems.first().mangaId) },
			)
			Spacer(Modifier.height(12.dp))
		}
	}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NeedsPickRow(
	items: List<AutoTrackItem>,
	imageLoader: ImageLoader,
	onOpen: (ScrobblerService?) -> Unit,
	onDismiss: () -> Unit,
) {
	val first = items.first()
	val missingServices = trackerOrder.filter { service -> items.any { it.service == service.id } }
	val hasUnknownService = items.any { item -> trackerOrder.none { it.id == item.service } }
	Card(
		modifier = Modifier.fillMaxWidth().clickable { onOpen(missingServices.firstOrNull()) },
	) {
		Row(
			modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			AsyncImage(
				model = first.coverUrl,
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
					text = first.title,
					style = MaterialTheme.typography.titleMedium,
					maxLines = 2,
					overflow = TextOverflow.Ellipsis,
				)
				Spacer(Modifier.height(7.dp))
				// Only the trackers still missing this comic, lined up and highlighted.
				FlowRow(
					horizontalArrangement = Arrangement.spacedBy(6.dp),
					verticalArrangement = Arrangement.spacedBy(6.dp),
				) {
					missingServices.forEach { service -> MissingTrackerChip(service) }
					if (hasUnknownService) {
						MissingTrackerChip(null)
					}
				}
				Spacer(Modifier.height(7.dp))
				Text(
					text = items.map { item ->
						stringResource(
							when (item.reason) {
								AutoTrackItem.Reason.AMBIGUOUS -> R.string.auto_track_reason_ambiguous
								AutoTrackItem.Reason.DUPLICATE -> R.string.auto_track_reason_duplicate
								AutoTrackItem.Reason.FAILED -> R.string.auto_track_reason_failed
								else -> R.string.auto_track_reason_not_found
							},
						)
					}.distinct().joinToString(" · "),
					style = MaterialTheme.typography.bodySmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			}
			IconButton(onClick = onDismiss) {
				Icon(
					painter = painterResource(R.drawable.ic_close),
					contentDescription = stringResource(R.string.auto_track_dismiss),
					tint = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			}
		}
	}
}

@Composable
private fun MissingTrackerChip(service: ScrobblerService?) {
	Row(
		modifier = Modifier
			.clip(RoundedCornerShape(999.dp))
			.background(MaterialTheme.colorScheme.primaryContainer)
			.border(
				width = 1.dp,
				color = MaterialTheme.colorScheme.primary,
				shape = RoundedCornerShape(999.dp),
			)
			.padding(horizontal = 9.dp, vertical = 5.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		Icon(
			painter = rememberAnyDrawablePainter(service?.iconResId ?: R.drawable.ic_sync),
			contentDescription = null,
			// Full-colour bitmap logos (SauceTracker) must never be tinted into a silhouette.
			tint = if (service?.isBitmapIcon == true) {
				Color.Unspecified
			} else {
				MaterialTheme.colorScheme.onPrimaryContainer
			},
			modifier = Modifier.size(18.dp),
		)
		Spacer(Modifier.width(6.dp))
		Text(
			text = service?.let { stringResource(it.titleResId) }
				?: stringResource(R.string.unknown),
			style = MaterialTheme.typography.labelLarge,
			color = MaterialTheme.colorScheme.onPrimaryContainer,
			maxLines = 1,
		)
	}
}

@HiltViewModel
class AutoTrackNeedsPickViewModel @Inject constructor(
	private val store: AutoTrackStore,
	private val db: MangaDatabase,
	private val mangaDataRepository: MangaDataRepository,
) : ViewModel() {

	private val _items = MutableStateFlow<List<AutoTrackItem>>(emptyList())
	val items: StateFlow<List<AutoTrackItem>> = _items.asStateFlow()

	val onOpenSheet = MutableSharedFlow<Pair<Manga, ScrobblerService?>>(extraBufferCapacity = 1)
	val onError = MutableSharedFlow<Throwable>(extraBufferCapacity = 1)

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

	fun openComic(mangaId: Long, firstMissingService: ScrobblerService?) {
		viewModelScope.launch {
			runCatching {
				val manga = checkNotNull(
					mangaDataRepository.findMangaById(mangaId, withChapters = true),
				)
				onOpenSheet.tryEmit(manga to firstMissingService)
			}.onFailure {
				it.printStackTraceDebug()
				onError.tryEmit(it)
			}
		}
	}

	/** Dismissing a comic row dismisses every tracker still waiting on that comic. */
	fun dismissComic(mangaId: Long) {
		viewModelScope.launch {
			store.update { state ->
				state.copy(needsPick = state.needsPick.filterNot { it.mangaId == mangaId })
			}
		}
	}
}
