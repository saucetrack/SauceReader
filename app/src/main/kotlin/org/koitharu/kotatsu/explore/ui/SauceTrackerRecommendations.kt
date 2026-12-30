package org.koitharu.kotatsu.explore.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceRecommendation

/**
 * SauceTracker recommendations rail for Browse/Explore. Rendered only when the API returned
 * picks; a failure upstream leaves [items] empty and the rail simply does not exist.
 * Tapping a pick opens title search so the reader chooses their source.
 */
@Composable
fun SauceTrackerRecommendationsRail(
	items: List<SauceRecommendation>,
	onItemClick: (SauceRecommendation) -> Unit,
	modifier: Modifier = Modifier,
) {
	if (items.isEmpty()) return
	Column(modifier = modifier.fillMaxWidth()) {
		Text(
			text = stringResource(R.string.saucetracker_recommendations),
			style = MaterialTheme.typography.titleMedium,
			color = MaterialTheme.colorScheme.onSurface,
		)
		Spacer(Modifier.height(8.dp))
		LazyRow(
			horizontalArrangement = Arrangement.spacedBy(12.dp),
			contentPadding = PaddingValues(end = 4.dp),
		) {
			items(items, key = { it.workId }) { item ->
				Column(
					modifier = Modifier
						.width(112.dp)
						.clickable { onItemClick(item) },
				) {
					Box(
						modifier = Modifier
							.size(width = 112.dp, height = 156.dp)
							.clip(RoundedCornerShape(14.dp))
							.background(MaterialTheme.colorScheme.surfaceContainer),
					) {
						AsyncImage(
							model = item.coverUrl,
							contentDescription = item.title,
							contentScale = ContentScale.Crop,
							modifier = Modifier
								.size(width = 112.dp, height = 156.dp),
						)
					}
					Spacer(Modifier.height(6.dp))
					Text(
						text = item.title,
						style = MaterialTheme.typography.bodyMedium,
						color = MaterialTheme.colorScheme.onSurface,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis,
					)
					val caption = item.reason ?: item.subtitle
					if (!caption.isNullOrBlank()) {
						Text(
							text = caption,
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant,
							maxLines = 2,
							overflow = TextOverflow.Ellipsis,
							modifier = Modifier.padding(top = 2.dp),
						)
					}
				}
			}
		}
	}
}
