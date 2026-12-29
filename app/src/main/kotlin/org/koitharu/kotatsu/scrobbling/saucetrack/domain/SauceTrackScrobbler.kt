package org.koitharu.kotatsu.scrobbling.saucetrack.domain

import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceMatchHints
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceTrackRepository
import javax.inject.Inject
import javax.inject.Singleton

// SauceTrack scores are 0..10 (half stars on the site)
private const val RATING_MAX = 10f

@Singleton
class SauceTrackScrobbler @Inject constructor(
	private val repository: SauceTrackRepository,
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

	fun hintsFor(manga: Manga) = SauceMatchHints(
		title = manga.title,
		author = manga.authors.firstOrNull(),
		totalChapters = manga.chapters?.size?.takeIf { it > 0 },
		synopsis = manga.description,
	)

	suspend fun findMangaWithHints(query: String, manga: Manga): List<ScrobblerManga> =
		repository.findMangaWithHints(query, 0, hintsFor(manga))

	/** Throws AmbiguousMatchException with picker candidates when the server cannot auto-match. */
	suspend fun bindByTitle(manga: Manga, chapter: Int, placeholderChapter: Boolean): Long =
		repository.bindByTitle(hintsFor(manga), chapter, placeholderChapter)

	suspend fun confirmCandidate(manga: Manga, targetId: Long, chapter: Int, placeholderChapter: Boolean) =
		repository.confirmCandidate(hintsFor(manga), targetId, chapter, placeholderChapter)
}
