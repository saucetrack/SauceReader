package org.koitharu.kotatsu.scrobbling.saucetrack.data

import okhttp3.Request
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerInterceptor
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService

/**
 * SauceTrack auth is a pasted API key, stored as the access token. The base interceptor sends it
 * as `Authorization: Bearer <key>`, which the SauceTrack API accepts alongside `X-Api-Key`.
 * There is no OAuth endpoint, so no path segment is exempted from signing.
 */
class SauceTrackInterceptor(
	storage: ScrobblerStorage,
) : ScrobblerInterceptor(ScrobblerService.SAUCETRACK, storage, authPathSegment = "oauth-never") {

	override fun addHeaders(request: Request.Builder) {
		request.header(CommonHeaders.ACCEPT, JSON)
	}
}
