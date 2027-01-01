package org.koitharu.kotatsu.scrobbling.common.domain.model

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import org.koitharu.kotatsu.R

enum class ScrobblerService(
	val id: Int,
	@StringRes val titleResId: Int,
	@DrawableRes val iconResId: Int,
	/** A full-color bitmap logo, which tinting would flatten into a silhouette. */
	val isBitmapIcon: Boolean = false,
) {

	// SauceReader trackers: SauceTracker, MangaUpdates, MyAnimeList and Comick (ZE, 2027-01-01).
	MAL(3, R.string.mal, R.drawable.ic_mal),
	// PNG, not ic_saucetrack: that is an <inset> drawable, which Compose painterResource
	// cannot load (crash in ScrobblerLabel). sauce_icon is the same mark as a raster.
	SAUCETRACK(7, R.string.saucetrack, R.drawable.sauce_icon, isBitmapIcon = true),
	MANGAUPDATES(8, R.string.mangaupdates, R.drawable.ic_mangaupdates),
	// Id 6 is upstream DropSauce/Mihon-era Comick id, kept so old rows/backups still map.
	COMICK(6, R.string.comick, R.drawable.ic_comick),
}
