package org.koitharu.kotatsu.scrobbling.mangaupdates.data

import okhttp3.Request
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerInterceptor
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService

/**
 * MangaUpdates auth is a session token from PUT /v1/account/login, stored as the access token and
 * sent as `Authorization: Bearer <token>` by the base interceptor. The login call itself is exempt
 * from signing (and from the 401-means-signed-out handling) via its "login" path segment.
 */
class MangaUpdatesInterceptor(
	storage: ScrobblerStorage,
) : ScrobblerInterceptor(ScrobblerService.MANGAUPDATES, storage, authPathSegment = "login") {

	override fun addHeaders(request: Request.Builder) {
		request.header(CommonHeaders.ACCEPT, JSON)
	}
}
