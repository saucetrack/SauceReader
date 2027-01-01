package org.koitharu.kotatsu.scrobbling.common.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import org.koitharu.kotatsu.scrobbling.common.domain.ScrobblerRepositoryMap
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerUser
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivity
import org.koitharu.kotatsu.scrobbling.saucetrack.ui.SauceTrackAuthActivity
import javax.inject.Inject

class ScrobblerAuthHelper @Inject constructor(
	private val repositoriesMap: ScrobblerRepositoryMap,
) {

	fun isAuthorized(scrobbler: ScrobblerService) = repositoriesMap[scrobbler].isAuthorized

	fun getCachedUser(scrobbler: ScrobblerService): ScrobblerUser? {
		return repositoriesMap[scrobbler].cachedUser
	}

	suspend fun getUser(scrobbler: ScrobblerService): ScrobblerUser {
		return repositoriesMap[scrobbler].loadUser()
	}

	@SuppressLint("UnsafeImplicitIntentLaunch")
	fun startAuth(context: Context, scrobbler: ScrobblerService) = runCatching {
		when (scrobbler) {
			ScrobblerService.SAUCETRACK ->
				// API key paste screen, no browser OAuth
				context.startActivity(Intent(context, SauceTrackAuthActivity::class.java))

			ScrobblerService.MANGAUPDATES ->
				// Username/password screen, no browser OAuth
				context.startActivity(Intent(context, MangaUpdatesAuthActivity::class.java))

			else -> {
				if (scrobbler == ScrobblerService.COMICK &&
					context.getString(R.string.comick_clientId).isBlank()
				) {
					error("Comick sign-in is not set up yet in this build")
				}
				val repository = repositoriesMap[scrobbler]
				val intent = Intent(Intent.ACTION_VIEW)
				intent.data = repository.oauthUrl.toUri()
				context.startActivity(intent)
			}
		}
	}
}
