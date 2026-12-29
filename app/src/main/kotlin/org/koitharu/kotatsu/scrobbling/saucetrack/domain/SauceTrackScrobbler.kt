package org.koitharu.kotatsu.scrobbling.saucetrack.domain

import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceTrackRepository
import javax.inject.Inject
import javax.inject.Singleton

// SauceTrack scores are 0..10 (half stars on the site)
private const val RATING_MAX = 10f

@Singleton
class SauceTrackScrobbler @Inject constructor(
	repository: SauceTrackRepository,
	db: MangaDatabase,
	mangaRepositoryFactory: MangaRepository.Factory,
) : Scrobbler(db, ScrobblerService.SAUCETRACK, repository, mangaRepositoryFactory, RATING_MAX) {

	init {
		// SauceTrack's own status names (POST /api/v1/list)
		statuses[ScrobblingStatus.PLANNED] = "planning"
		statuses[ScrobblingStatus.READING] = "current"
		statuses[ScrobblingStatus.RE_READING] = "repeating"
		statuses[ScrobblingStatus.COMPLETED] = "completed"
		statuses[ScrobblingStatus.ON_HOLD] = "paused"
		statuses[ScrobblingStatus.DROPPED] = "dropped"
	}
}
