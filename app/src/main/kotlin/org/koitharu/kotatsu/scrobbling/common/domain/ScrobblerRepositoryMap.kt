package org.koitharu.kotatsu.scrobbling.common.domain

import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerRepository
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.comick.data.ComickRepository
import org.koitharu.kotatsu.scrobbling.mal.data.MALRepository
import org.koitharu.kotatsu.scrobbling.mangaupdates.data.MangaUpdatesRepository
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceTrackRepository
import javax.inject.Inject
import javax.inject.Provider

class ScrobblerRepositoryMap @Inject constructor(
	private val malRepository: Provider<MALRepository>,
	private val sauceTrackRepository: Provider<SauceTrackRepository>,
	private val mangaUpdatesRepository: Provider<MangaUpdatesRepository>,
	private val comickRepository: Provider<ComickRepository>,
) {

	operator fun get(scrobblerService: ScrobblerService): ScrobblerRepository = when (scrobblerService) {
		ScrobblerService.MAL -> malRepository
		ScrobblerService.SAUCETRACK -> sauceTrackRepository
		ScrobblerService.MANGAUPDATES -> mangaUpdatesRepository
		ScrobblerService.COMICK -> comickRepository
	}.get()
}
