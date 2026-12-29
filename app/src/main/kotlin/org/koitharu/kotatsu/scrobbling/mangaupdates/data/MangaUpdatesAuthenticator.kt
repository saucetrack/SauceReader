package org.koitharu.kotatsu.scrobbling.mangaupdates.data

import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerAuthenticator
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerType
import javax.inject.Inject
import javax.inject.Provider

/**
 * MangaUpdates session tokens cannot be refreshed without the user's password, which SauceReader
 * never stores: a 401 means the session expired and the user signs in again.
 * [MangaUpdatesRepository.authorize] with no code therefore throws, which the base authenticator
 * turns into "give up and surface the 401" instead of a retry loop.
 */
class MangaUpdatesAuthenticator @Inject constructor(
	@ScrobblerType(ScrobblerService.MANGAUPDATES) storage: ScrobblerStorage,
	repositoryProvider: Provider<MangaUpdatesRepository>,
) : ScrobblerAuthenticator(storage, repositoryProvider)
