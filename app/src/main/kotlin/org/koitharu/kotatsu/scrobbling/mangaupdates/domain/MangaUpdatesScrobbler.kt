package org.koitharu.kotatsu.scrobbling.mangaupdates.domain

import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import org.koitharu.kotatsu.scrobbling.mangaupdates.data.MangaUpdatesRepository
import javax.inject.Inject
import javax.inject.Singleton

// MangaUpdates user ratings are 0..10
private const val RATING_MAX = 10f

@Singleton
class MangaUpdatesScrobbler @Inject constructor(
	repository: MangaUpdatesRepository,
	db: MangaDatabase,
	mangaRepositoryFactory: MangaRepository.Factory,
) : Scrobbler(db, ScrobblerService.MANGAUPDATES, repository, mangaRepositoryFactory, RATING_MAX) {

	init {
		// MangaUpdates system list types (GET /v1/lists). There is no re-reading list,
		// and "unfinished" is its dropped equivalent.
		statuses[ScrobblingStatus.PLANNED] = "wish"
		statuses[ScrobblingStatus.READING] = "read"
		statuses[ScrobblingStatus.COMPLETED] = "complete"
		statuses[ScrobblingStatus.ON_HOLD] = "hold"
		statuses[ScrobblingStatus.DROPPED] = "unfinished"
	}
}
