package org.koitharu.kotatsu.favourites.ui.duplicates

import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.koitharu.kotatsu.alternatives.domain.MigrateUseCase
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.favourites.domain.DuplicateGroup
import org.koitharu.kotatsu.favourites.domain.DuplicatesUseCase
import javax.inject.Inject

sealed interface MergeDuplicatesState {

	data object Scanning : MergeDuplicatesState

	data object Empty : MergeDuplicatesState

	data class Groups(
		val groups: List<DuplicateGroup>,
		/** Group key -> manga id of the copy the user picked to keep. Absent = the suggested keeper. */
		val keepers: Map<String, Long> = emptyMap(),
		val mergingKey: String? = null,
	) : MergeDuplicatesState {

		fun keeperId(group: DuplicateGroup): Long =
			keepers[group.key]?.takeIf { id -> group.entries.any { it.manga.id == id } }
				?: group.entries.first().manga.id
	}
}

/**
 * Drives the library-wide merge-duplicates sheet. The scan only ever suggests: a group merges
 * solely when the user confirms it in the UI, into the keeper they picked (the furthest-read
 * copy by default). Merging itself is [MigrateUseCase] per merged-away copy, which unions
 * categories, progress, bookmarks and tracker links onto the keeper.
 */
@HiltViewModel
class MergeDuplicatesViewModel @Inject constructor(
	private val duplicatesUseCase: DuplicatesUseCase,
	private val migrateUseCase: MigrateUseCase,
) : BaseViewModel() {

	private val _state = MutableStateFlow<MergeDuplicatesState>(MergeDuplicatesState.Scanning)
	val state: StateFlow<MergeDuplicatesState> = _state

	/** Title of the keeper a group just merged into, for the confirmation toast. */
	val onMerged = MutableEventFlow<String>()

	init {
		launchJob(Dispatchers.Default) {
			refresh()
		}
	}

	fun selectKeeper(group: DuplicateGroup, mangaId: Long) {
		_state.update { current ->
			if (current !is MergeDuplicatesState.Groups || current.mergingKey != null) {
				current
			} else {
				current.copy(keepers = current.keepers + (group.key to mangaId))
			}
		}
	}

	fun merge(group: DuplicateGroup) {
		val current = _state.value as? MergeDuplicatesState.Groups ?: return
		if (current.mergingKey != null) {
			return
		}
		val keeper = group.entries.firstOrNull { it.manga.id == current.keeperId(group) } ?: return
		_state.value = current.copy(mergingKey = group.key)
		launchLoadingJob(Dispatchers.Default) {
			try {
				for (entry in group.entries) {
					if (entry.manga.id != keeper.manga.id) {
						migrateUseCase(
							oldManga = entry.manga,
							newManga = keeper.manga,
							migrateProgress = true,
						)
					}
				}
				onMerged.call(keeper.manga.title)
			} finally {
				// Re-scan either way: on success the group is gone, on a part-way failure the
				// sheet must show what is actually left rather than the stale suggestion.
				refresh()
			}
		}
	}

	private suspend fun refresh() {
		val previousKeepers = (_state.value as? MergeDuplicatesState.Groups)?.keepers.orEmpty()
		val groups = duplicatesUseCase.scanLibrary()
		_state.value = if (groups.isEmpty()) {
			MergeDuplicatesState.Empty
		} else {
			MergeDuplicatesState.Groups(
				groups = groups,
				keepers = previousKeepers.filterKeys { key -> groups.any { it.key == key } },
			)
		}
	}
}
