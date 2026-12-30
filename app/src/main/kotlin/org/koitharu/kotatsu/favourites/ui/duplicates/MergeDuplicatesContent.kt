package org.koitharu.kotatsu.favourites.ui.duplicates

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.favourites.domain.DuplicateGroup

private val ContentPadding = 8.dp

/**
 * Library-wide duplicate suggestions, grouped. Confirm-only by design: tapping a card merely
 * chooses which copy would be kept, and the merge itself still needs the confirmation dialog —
 * a title match is a guess, and merging removes copies from the library.
 */
@Composable
fun MergeDuplicatesContent(
	state: MergeDuplicatesState,
	imageLoader: ImageLoader,
	onSelectKeeper: (DuplicateGroup, Long) -> Unit,
	onMerge: (DuplicateGroup) -> Unit,
) {
	var pendingGroup by remember { mutableStateOf<DuplicateGroup?>(null) }
	Column(modifier = Modifier.padding(top = 12.dp, bottom = 24.dp)) {
		Text(
			text = stringResource(R.string.merge_duplicates),
			style = MaterialTheme.typography.titleLarge,
			color = MaterialTheme.colorScheme.onSurface,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier.padding(horizontal = ContentPadding),
		)
		Spacer(Modifier.height(16.dp))
		when (state) {
			MergeDuplicatesState.Scanning -> StatusRow(
				text = stringResource(R.string.merge_duplicates_scanning),
				showProgress = true,
			)

			MergeDuplicatesState.Empty -> StatusRow(
				text = stringResource(R.string.merge_duplicates_empty),
				showProgress = false,
			)

			is MergeDuplicatesState.Groups -> {
				Text(
					text = stringResource(R.string.merge_duplicates_summary),
					style = MaterialTheme.typography.bodySmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
					modifier = Modifier.padding(horizontal = ContentPadding),
				)
				Spacer(Modifier.height(16.dp))
				LazyColumn(
					contentPadding = PaddingValues(horizontal = ContentPadding),
					verticalArrangement = Arrangement.spacedBy(24.dp),
					modifier = Modifier.weight(1f, fill = false),
				) {
					items(items = state.groups, key = { it.key }) { group ->
						DuplicateGroupSection(
							group = group,
							keeperId = state.keeperId(group),
							isMerging = state.mergingKey == group.key,
							isEnabled = state.mergingKey == null,
							imageLoader = imageLoader,
							onSelectKeeper = { onSelectKeeper(group, it) },
							onMergeClick = { pendingGroup = group },
						)
					}
				}
			}
		}
	}
	pendingGroup?.let { group ->
		val keeperTitle = (state as? MergeDuplicatesState.Groups)
			?.let { groups -> group.entries.firstOrNull { it.manga.id == groups.keeperId(group) } }
			?.manga?.title
			?: group.entries.first().manga.title
		AlertDialog(
			onDismissRequest = { pendingGroup = null },
			icon = {
				Icon(
					painter = painterResource(R.drawable.ic_merge),
					contentDescription = null,
				)
			},
			title = { Text(stringResource(R.string.merge_duplicates_confirm_title, keeperTitle)) },
			text = { Text(stringResource(R.string.merge_duplicates_confirm_message)) },
			confirmButton = {
				Button(
					onClick = {
						pendingGroup = null
						onMerge(group)
					},
				) {
					Text(stringResource(R.string.merge_duplicates))
				}
			},
			dismissButton = {
				TextButton(onClick = { pendingGroup = null }) {
					Text(stringResource(android.R.string.cancel))
				}
			},
		)
	}
}

@Composable
private fun StatusRow(text: String, showProgress: Boolean) {
	Row(
		verticalAlignment = Alignment.CenterVertically,
		modifier = Modifier
			.fillMaxWidth()
			.padding(horizontal = ContentPadding, vertical = 24.dp),
	) {
		if (showProgress) {
			CircularProgressIndicator(modifier = Modifier.size(24.dp))
			Spacer(Modifier.width(16.dp))
		}
		Text(
			text = text,
			style = MaterialTheme.typography.bodyMedium,
			color = MaterialTheme.colorScheme.onSurfaceVariant,
		)
	}
}

@Composable
private fun DuplicateGroupSection(
	group: DuplicateGroup,
	keeperId: Long,
	isMerging: Boolean,
	isEnabled: Boolean,
	imageLoader: ImageLoader,
	onSelectKeeper: (Long) -> Unit,
	onMergeClick: () -> Unit,
) {
	Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
		Text(
			text = if (group.hasSharedTracker) {
				stringResource(R.string.merge_duplicates_shared_tracker)
			} else if (group.confidence >= 100) {
				stringResource(R.string.merge_duplicates_same_title)
			} else {
				stringResource(R.string.merge_duplicates_likely_match, group.confidence)
			},
			style = MaterialTheme.typography.labelLarge,
			color = MaterialTheme.colorScheme.primary,
		)
		for (entry in group.entries) {
			val isKeeper = entry.manga.id == keeperId
			MangaChoiceCard(
				manga = entry.manga,
				imageLoader = imageLoader,
				chaptersCount = entry.chaptersCount,
				chaptersDiff = 0,
				progress = entry.progress,
				categories = entry.categories,
				enabled = isEnabled,
				onClick = { onSelectKeeper(entry.manga.id) },
				isSelected = isKeeper,
				showPreviewBadge = false,
			) {
				FilledTonalButton(
					onClick = { onSelectKeeper(entry.manga.id) },
					enabled = isEnabled && !isKeeper,
					shape = RoundedCornerShape(20.dp),
				) {
					if (isKeeper) {
						Icon(
							painter = painterResource(R.drawable.ic_check),
							contentDescription = null,
							modifier = Modifier.size(18.dp),
						)
						Spacer(Modifier.width(6.dp))
					}
					Text(
						text = stringResource(
							if (isKeeper) {
								R.string.merge_duplicates_keeping
							} else {
								R.string.merge_duplicates_keep
							},
						),
						style = MaterialTheme.typography.labelLarge,
					)
				}
			}
		}
		Button(
			onClick = onMergeClick,
			enabled = isEnabled,
			shape = RoundedCornerShape(28.dp),
			modifier = Modifier
				.fillMaxWidth()
				.height(52.dp),
		) {
			if (isMerging) {
				CircularProgressIndicator(
					modifier = Modifier.size(20.dp),
					color = MaterialTheme.colorScheme.onPrimary,
				)
			} else {
				Icon(
					painter = painterResource(R.drawable.ic_merge),
					contentDescription = null,
					modifier = Modifier.size(20.dp),
				)
			}
			Spacer(Modifier.width(10.dp))
			Text(
				text = stringResource(R.string.merge_duplicates),
				style = MaterialTheme.typography.titleMedium,
			)
		}
	}
}
