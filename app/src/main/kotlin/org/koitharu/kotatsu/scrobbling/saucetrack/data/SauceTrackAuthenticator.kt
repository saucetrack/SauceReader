package org.koitharu.kotatsu.scrobbling.saucetrack.data

import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerAuthenticator
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerType
import javax.inject.Inject
import javax.inject.Provider

/**
 * SauceTrack API keys do not expire or refresh: a 401 means the key was revoked or is wrong, and
 * the user has to paste a new one. [SauceTrackRepository.authorize] with no code therefore throws,
 * which the base authenticator turns into "give up and surface the 401" instead of a retry loop.
 */
class SauceTrackAuthenticator @Inject constructor(
	@ScrobblerType(ScrobblerService.SAUCETRACK) storage: ScrobblerStorage,
	repositoryProvider: Provider<SauceTrackRepository>,
) : ScrobblerAuthenticator(storage, repositoryProvider)
