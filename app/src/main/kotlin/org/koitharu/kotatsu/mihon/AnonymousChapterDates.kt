package org.koitharu.kotatsu.mihon

import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.atomic.AtomicReference

/**
 * Some sources (MangaGeko) serve logged-in pages whose chapter-date markup their
 * extension cannot parse, so every chapter arrives dateless while the user is
 * signed in, and dated once cookies are cleared. When that happens the repository
 * re-fetches the chapter list once with login cookies withheld from that single
 * request and merges only the dates. Stored cookies are never touched: the strip
 * happens on the wire, and Set-Cookie on the retry response is dropped before
 * OkHttp's bridge can save it, so the session stays exactly as it was.
 *
 * The active window is global rather than thread-local because extensions hop
 * threads freely (coroutine async, Rx schedulers) between the repository call and
 * the actual HTTP request. It is host-scoped, expires on its own, and retries are
 * serialized app-wide by the repository, so the only requests affected are ones to
 * the same host inside that brief window.
 */
object AnonymousDatesRetry {

	private class Window(val host: String, val expiresAtMillis: Long)

	private val active = AtomicReference<Window?>(null)

	/** Runs [block] with login cookies withheld from requests to [host] (and its subdomains). */
	suspend fun <T> run(host: String, block: suspend () -> T): T {
		// The extension client caps a call at two minutes; the window never outlives that by much.
		active.set(Window(host.lowercase(), System.currentTimeMillis() + WINDOW_MILLIS))
		try {
			return block()
		} finally {
			active.set(null)
		}
	}

	fun isActiveFor(requestHost: String): Boolean {
		val window = active.get() ?: return false
		if (System.currentTimeMillis() > window.expiresAtMillis) return false
		return hostMatches(window.host, requestHost.lowercase())
	}

	private const val WINDOW_MILLIS = 3 * 60_000L
}

/** True when [requestHost] is [host], a subdomain of it, or its parent (api.example.com vs example.com). */
internal fun hostMatches(host: String, requestHost: String): Boolean =
	requestHost == host || requestHost.endsWith(".$host") || host.endsWith(".$requestHost")

/**
 * The Cookie header with everything except Cloudflare clearance removed, or null
 * when nothing may be sent. cf_clearance stays so the anonymous request is not
 * met with a challenge the logged-in one already solved.
 */
internal fun stripLoginCookies(cookieHeader: String?): String? {
	if (cookieHeader.isNullOrBlank()) return null
	return cookieHeader.split(';')
		.map { it.trim() }
		.filter { it.substringBefore('=').trim() == "cf_clearance" }
		.joinToString("; ")
		.ifEmpty { null }
}

/** All chapters dateless, or at least 90% of a longer list. [normalizedDates] are post-normalization. */
internal fun isNearlyDateless(normalizedDates: List<Long>): Boolean {
	if (normalizedDates.isEmpty()) return false
	val dateless = normalizedDates.count { it <= 0L }
	return dateless == normalizedDates.size ||
		(normalizedDates.size >= 10 && dateless * 10 >= normalizedDates.size * 9)
}

/**
 * Network interceptor on the shared extension client. Network level is required:
 * OkHttp's bridge adds the Cookie header from the jar after application
 * interceptors run, and saves Set-Cookie from the response on the way back, so
 * only here can both be withheld without touching the stored session.
 */
class AnonymousDatesInterceptor : Interceptor {

	override fun intercept(chain: Interceptor.Chain): Response {
		val request = chain.request()
		if (!AnonymousDatesRetry.isActiveFor(request.url.host)) {
			return chain.proceed(request)
		}
		val anonymous = request.newBuilder().apply {
			removeHeader("Cookie")
			stripLoginCookies(request.header("Cookie"))?.let { header("Cookie", it) }
		}.build()
		val response = chain.proceed(anonymous)
		// Drop Set-Cookie so the anonymous response cannot overwrite the stored login session.
		return if (response.headers("Set-Cookie").isEmpty()) {
			response
		} else {
			response.newBuilder().removeHeader("Set-Cookie").build()
		}
	}
}
