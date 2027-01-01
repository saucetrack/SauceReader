package org.koitharu.kotatsu.scrobbling.saucetrack.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.json.getStringOrNull
import org.koitharu.kotatsu.parsers.util.json.mapJSONNotNull
import org.koitharu.kotatsu.scrobbling.common.data.BaseScrobblerRepository
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.scrobbling.common.domain.isTitleMatch
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaType
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerType
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerUser
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

private const val SITE_URL = "https://saucetracker.vercel.app"
private const val API_URL = "$SITE_URL/api/v1"
private const val SEARCH_LIMIT = 20
private const val RATING_MAX = 10f

/** How long a fetched /api/v1/list is reused; the API has no single-entry read, so this avoids
 *  downloading the whole list for every title during bulk linking. */
private const val LIST_CACHE_MS = 60_000L
private const val KEY_DISPLAY_NAME = "connect_display_name"

/**
 * SauceTrack (saucetracker.vercel.app) as a tracker.
 *
 * Auth is a user-pasted API key from the site's Settings -> API keys, stored as the access token
 * and sent as a Bearer token by [SauceTrackInterceptor]. A full-scope key is required: a
 * progress-only key can call POST /api/v1/progress but is refused by /api/v1/list, which linking,
 * status, score and notes all need.
 *
 * SauceTrack work ids are strings ("mb-123", "custom-…") while the scrobbling tables key remote
 * entries by Long, so the target id is a stable hash of the work id and the work id itself is kept
 * in [ScrobblerStorage] next to it. If that mapping is lost (reinstall, restored backup), it is
 * rebuilt from /api/v1/list by hashing the list's work ids.
 */
@Singleton
class SauceTrackRepository @Inject constructor(
	@ApplicationContext private val context: Context,
	@ScrobblerType(ScrobblerService.SAUCETRACK) okHttp: OkHttpClient,
	@ScrobblerType(ScrobblerService.SAUCETRACK) storage: ScrobblerStorage,
	db: MangaDatabase,
) : BaseScrobblerRepository(ScrobblerService.SAUCETRACK, okHttp, storage, db) {

	@Volatile
	private var listCache: Pair<Long, List<JSONObject>>? = null

	/** Display name captured by one-tap connect, available before any loadUser() call. */
	val connectedDisplayName: String?
		get() = if (isAuthorized) {
			storage[KEY_DISPLAY_NAME]?.takeIf { it.isNotBlank() } ?: cachedUser?.nickname
		} else {
			null
		}

	/** Where API keys are created; the sign-in flow itself is the paste-key screen. */
	override val oauthUrl: String
		get() = "$SITE_URL/settings"

	override suspend fun authorize(code: String?) {
		val key = code?.trim().orEmpty()
		check(key.isNotEmpty()) { "SauceTrack API keys cannot be refreshed; paste a new key" }
		require(key.startsWith("st_")) { context.getString(R.string.saucetrack_invalid_key) }
		storage.accessToken = key
		storage.refreshToken = null
		try {
			// There is no /me endpoint for API keys yet, so the list is the validation call:
			// 200 = full key, 403 insufficient_scope = progress-only key, 401 = bad/revoked key.
			fetchList(force = true)
		} catch (e: SauceTrackApiException) {
			storage.clear()
			if (e.code == HttpURLConnection.HTTP_FORBIDDEN) {
				throw IOException(context.getString(R.string.saucetrack_full_key_required), e)
			}
			throw e
		} catch (e: Exception) {
			storage.clear()
			throw e
		}
	}

	/**
	 * One-tap connect: exchanges the single-use code from saucereader://auth for a full-scope
	 * API key, stores it exactly like a pasted key, and returns the account display name.
	 * The code and key are never logged.
	 */
	suspend fun exchangeConnectCode(code: String): String {
		val body = JSONObject().put("code", code).toString()
			.toRequestBody("application/json".toMediaType())
		val request = Request.Builder()
			.url("$API_URL/connect/exchange")
			.post(body)
			.build()
		val json = try {
			execute(request)
		} catch (e: SauceTrackApiException) {
			throw IOException(
				context.getString(
					when (e.code) {
						400 -> R.string.saucetracker_connect_invalid
						410 -> R.string.saucetracker_connect_expired
						429 -> R.string.saucetracker_connect_rate_limited
						else -> R.string.saucetracker_connect_failed
					},
				),
				e,
			)
		}
		val apiKey = json.getStringOrNull("apiKey")?.takeIf { it.startsWith("st_") }
			?: throw IOException(context.getString(R.string.saucetracker_connect_failed))
		val displayName = json.getStringOrNull("displayName")?.takeIf { it.isNotBlank() }
		authorize(apiKey)
		storage[KEY_DISPLAY_NAME] = displayName
		return displayName ?: context.getString(R.string.saucetrack_account)
	}

	override suspend fun loadUser(): ScrobblerUser {
		// Validates the key (and warms the list cache). Display name comes from the one-tap
		// connect exchange when available; pasted keys fall back to a placeholder.
		fetchList()
		return ScrobblerUser(
			id = 1L,
			nickname = storage[KEY_DISPLAY_NAME]?.takeIf { it.isNotBlank() }
				?: context.getString(R.string.saucetrack_account),
			avatar = null,
			service = ScrobblerService.SAUCETRACK,
		).also { storage.user = it }
	}

	override suspend fun deleteRate(entity: ScrobblingEntity) {
		val workId = workIdOf(entity.targetId) ?: return
		val url = "$API_URL/list".toHttpUrl().newBuilder()
			.addQueryParameter("workId", workId)
			.build()
		execute(Request.Builder().url(url).delete().build(), allowNotFound = true)
		listCache = null
	}

	override suspend fun findManga(query: String, offset: Int, type: ScrobblerMangaType): List<ScrobblerManga> =
		findMangaWithHints(query, offset, null)

	/**
	 * Search with matcher hints. GET /api/v1/search itself only takes q/section/limit and ranks
	 * server-side (alt titles, phonetic folding, learned aliases); author/totalChapters/synopsis
	 * are sent anyway for forward compatibility and used here to re-rank the slim results, whose
	 * authors/chapters fields the server returns.
	 */
	suspend fun findMangaWithHints(query: String, offset: Int, hints: SauceMatchHints?): List<ScrobblerManga> {
		// /api/v1/search has no offset; one page of best matches, like Comick.
		if (offset > 0 || query.isBlank()) return emptyList()
		val url = "$API_URL/search".toHttpUrl().newBuilder()
			.addQueryParameter("q", query)
			.addQueryParameter("section", "comics") // SauceReader tracks comics only
			.addQueryParameter("limit", SEARCH_LIMIT.toString())
			.apply {
				hints?.author?.takeIf { it.isNotBlank() }?.let { addQueryParameter("author", it) }
				hints?.totalChapters?.takeIf { it > 0 }?.let { addQueryParameter("totalChapters", it.toString()) }
				hints?.synopsis?.takeIf { it.isNotBlank() }?.let { addQueryParameter("synopsis", it.take(500)) }
			}
			.build()
		val items = execute(Request.Builder().url(url).get().build()).optJSONArray("items") ?: JSONArray()
		val results = items.mapJSONNotNull { json ->
			val workId = json.getStringOrNull("id") ?: return@mapJSONNotNull null
			val title = json.getStringOrNull("title") ?: return@mapJSONNotNull null
			val altTitles = json.optJSONArray("altTitles")?.let { arr ->
				(0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
			}.orEmpty()
			val titles = (listOfNotNull(
				title,
				json.getStringOrNull("nativeTitle"),
				json.getStringOrNull("romanizedTitle"),
			) + altTitles).distinct()
			val authors = json.optJSONArray("authors")?.let { arr ->
				(0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
			}.orEmpty()
			ScrobblerManga(
				id = rememberWorkId(workId),
				name = title,
				altName = titles.getOrNull(1),
				cover = json.getStringOrNull("thumb")?.takeIf { it.isNotBlank() } ?: json.getStringOrNull("cover"), // 200w cached thumb for speed
				url = seriesUrl(workId),
				isBestMatch = isTitleMatch(query, titles),
				kind = json.getStringOrNull("subtype"),
				year = json.optInt("year").takeIf { it > 0 },
				chapters = json.optInt("chapters").takeIf { it > 0 },
				primaryTitles = titles.take(3),
				titles = titles,
				author = authors.firstOrNull(),
				coverFallback = json.getStringOrNull("cover")?.takeIf { it.isNotBlank() },
			)
		}
		if (hints == null) return results
		// Hint re-rank: author overlap and chapter-count closeness nudge, never bury exact titles.
		return results.sortedByDescending { r ->
			var score = if (r.isBestMatch) 100 else 0
			val wantAuthor = hints.author?.lowercase().orEmpty()
			if (wantAuthor.isNotBlank() && r.author != null &&
				wantAuthor.split(' ').any { it.length > 2 && r.author.lowercase().contains(it) }
			) score += 8
			val wantChapters = hints.totalChapters ?: 0
			if (wantChapters > 0 && (r.chapters ?: 0) > 0) {
				val ratio = minOf(wantChapters, r.chapters!!).toFloat() / maxOf(wantChapters, r.chapters)
				score += when {
					ratio >= 0.8f -> 6
					ratio >= 0.5f -> 3
					ratio < 0.25f -> -6
					else -> 0
				}
			}
			score
		}
	}

	/**
	 * Title bind through POST /api/v1/progress, the endpoint that runs the server matcher
	 * (alt titles, phonetic, author/totalChapters/synopsis hints, learned aliases).
	 * Auto-match returns the target id; 409 ambiguous_title throws [AmbiguousMatchException]
	 * with candidates for a picker; 404 with candidates does the same.
	 * [chapter] is real reading progress, or 1 as a placeholder when nothing was read yet —
	 * a placeholder bind on a brand-new entry is reset to planning/0 so linking stays honest.
	 */
	suspend fun bindByTitle(hints: SauceMatchHints, chapter: Int, placeholderChapter: Boolean): Long {
		val body = hintsBody(hints).put("chapter", chapter.coerceAtLeast(1))
		val preExisting = runCatching { fetchList().mapNotNull { it.getStringOrNull("workId") }.toSet() }
			.getOrDefault(emptySet())
		val json = try {
			execute(postJson("$API_URL/progress", body))
		} catch (e: SauceTrackApiException) {
			if ((e.code == HttpURLConnection.HTTP_CONFLICT || e.code == HttpURLConnection.HTTP_NOT_FOUND) &&
				e.candidates.isNotEmpty()
			) {
				throw AmbiguousMatchException(e.candidates)
			}
			throw e
		}
		listCache = null
		val workId = json.optJSONObject("work")?.getStringOrNull("workId")
			?: throw IOException("SauceTracker: progress response had no work")
		if (placeholderChapter && workId !in preExisting) {
			// Undo the placeholder chapter: this was a match probe, not reading.
			runCatching { upsert(workId, status = "planning", progress = 0, score = null, notes = "") }
		}
		return rememberWorkId(workId)
	}

	/**
	 * Confirm a user-picked candidate: resending title + workId teaches the server the alias,
	 * so this title auto-matches next time. Best-effort; linking itself uses /api/v1/list.
	 */
	suspend fun confirmCandidate(hints: SauceMatchHints, targetId: Long, chapter: Int, placeholderChapter: Boolean) {
		val workId = workIdOf(targetId) ?: return
		val preExisting = listEntry(workId) != null
		val body = hintsBody(hints)
			.put("workId", workId)
			.put("chapter", chapter.coerceAtLeast(1))
		runCatching { execute(postJson("$API_URL/progress", body)) }
		listCache = null
		if (placeholderChapter && !preExisting) {
			runCatching { upsert(workId, status = "planning", progress = 0, score = null, notes = "") }
		}
	}

	private fun hintsBody(hints: SauceMatchHints): JSONObject = JSONObject()
		.put("title", hints.title)
		.put("section", "comics")
		.apply {
			hints.author?.takeIf { it.isNotBlank() }?.let { put("author", it) }
			hints.totalChapters?.takeIf { it > 0 }?.let { put("totalChapters", it) }
			hints.synopsis?.takeIf { it.isNotBlank() }?.let { put("synopsis", it.take(1000)) }
		}

	/** 409 ambiguous_title candidates -> picker rows (cover, title, subtype, chapters, confidence). */
	private fun parseCandidates(json: JSONObject?): List<ScrobblerManga> {
		val arr = json?.optJSONArray("candidates") ?: return emptyList()
		return arr.mapJSONNotNull { c ->
			val workId = c.getStringOrNull("workId") ?: return@mapJSONNotNull null
			val title = c.getStringOrNull("title") ?: return@mapJSONNotNull null
			ScrobblerManga(
				id = rememberWorkId(workId),
				name = title,
				altName = c.getStringOrNull("section"),
				cover = c.getStringOrNull("cover")?.takeIf { it.isNotBlank() },
				url = seriesUrl(workId),
				isBestMatch = false,
				kind = c.getStringOrNull("subtype"),
				chapters = c.optInt("chapters").takeIf { it > 0 },
				primaryTitles = listOf(title),
				titles = listOf(title),
				confidence = c.optInt("confidence").takeIf { it > 0 }
					?: c.optInt("score").takeIf { it > 0 },
			)
		}
	}

	override suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		val workId = checkNotNull(workIdOf(id)) {
			"SauceTrack work id for target $id is unknown; search for the title and link it again"
		}
		val url = "$API_URL/series".toHttpUrl().newBuilder()
			.addQueryParameter("id", workId)
			.build()
		val item = execute(Request.Builder().url(url).get().build()).getJSONObject("item")
		return ScrobblerMangaInfo(
			id = id,
			name = item.getStringOrNull("title") ?: workId,
			cover = (item.getStringOrNull("thumb") ?: item.getStringOrNull("cover")).orEmpty(),
			url = seriesUrl(workId),
			descriptionHtml = item.getStringOrNull("synopsis").orEmpty(),
			// Latest known chapter, which for ongoing series is not a final total
			totalChapters = item.optInt("chapters").takeIf { it > 0 }
				?: item.optInt("latestChapter").takeIf { it > 0 }
				?: 0,
		)
	}

	override suspend fun createRate(mangaId: Long, scrobblerMangaId: Long): Boolean {
		val workId = checkNotNull(workIdOf(scrobblerMangaId)) {
			"SauceTrack work id for target $scrobblerMangaId is unknown; search for the title and link it again"
		}
		listEntry(workId)?.let {
			saveEntry(mangaId, scrobblerMangaId, it)
			return true
		}
		// Placeholder status/progress; linkManga writes the real ones right after for new entries.
		val entry = upsert(workId, status = "current", progress = 0, score = null, notes = "")
		saveEntry(mangaId, scrobblerMangaId, entry)
		return false
	}

	override suspend fun refreshRate(entity: ScrobblingEntity): ScrobblingEntity {
		val workId = checkNotNull(workIdOf(entity.targetId)) {
			"SauceTrack work id for target ${entity.targetId} is unknown; search for the title and link it again"
		}
		val entry = checkNotNull(listEntry(workId, force = true)) {
			"Title is not in the SauceTrack list"
		}
		return saveEntry(entity.mangaId, entity.targetId, entry)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, chapter: Int) {
		val current = requireEntity(mangaId)
		val workId = checkNotNull(workIdOf(current.targetId)) {
			"SauceTrack work id for target ${current.targetId} is unknown; search for the title and link it again"
		}
		if (chapter <= 0) {
			// /api/v1/progress only accepts chapter > 0; write the entry directly instead.
			val entry = upsert(
				workId,
				status = current.status ?: "current",
				progress = chapter,
				score = current.rating.takeIf { it > 0f }?.times(RATING_MAX),
				notes = current.comment.orEmpty(),
			)
			saveEntry(mangaId, current.targetId, entry)
			return
		}
		try {
			// The reader-integration endpoint: moves planning -> current, keeps status/score/notes,
			// and never lowers progress without an explicit confirm.
			val body = JSONObject()
				.put("workId", workId)
				.put("chapter", chapter)
			execute(postJson("$API_URL/progress", body))
			listCache = null
		} catch (e: SauceTrackApiException) {
			if (e.code != HttpURLConnection.HTTP_CONFLICT) throw e
			// 409 decrease_needs_confirm: the site already has a higher chapter. Keep it, and
			// refresh the local row from the list below instead of pushing progress backwards.
		}
		listEntry(workId, force = true)?.let { saveEntry(mangaId, current.targetId, it) }
	}

	override suspend fun updateRate(
		rateId: Int,
		mangaId: Long,
		rating: Float,
		status: String?,
		comment: String?,
		setStartDate: Boolean, // SauceTrack stamps started_at itself; it cannot be forced via the API
		chapter: Int?,
	) {
		val current = requireEntity(mangaId)
		val workId = checkNotNull(workIdOf(current.targetId)) {
			"SauceTrack work id for target ${current.targetId} is unknown; search for the title and link it again"
		}
		val entry = upsert(
			workId,
			status = status ?: current.status ?: "current",
			progress = chapter ?: current.chapter,
			// rating arrives already scaled to 0..10 by the scrobbler; 0 means unrated
			score = rating.takeIf { it > 0f },
			notes = comment.orEmpty(),
		)
		saveEntry(mangaId, current.targetId, entry)
	}

	// --- API plumbing ---

	private class SauceTrackApiException(
		val code: Int,
		message: String,
		val candidates: List<ScrobblerManga> = emptyList(),
	) : IOException(message)

	private fun postJson(url: String, body: JSONObject): Request = Request.Builder()
		.url(url)
		.post(body.toString().toRequestBody("application/json".toMediaType()))
		.build()

	/** Runs [request] and returns the JSON body, turning SauceTrack's {error, hint} into an exception. */
	private suspend fun execute(request: Request, allowNotFound: Boolean = false): JSONObject {
		val response = okHttp.newCall(request).await()
		val text = response.use { it.body.string() }
		val json = runCatching { JSONObject(text) }.getOrNull()
		if (!response.isSuccessful) {
			if (allowNotFound && response.code == HttpURLConnection.HTTP_NOT_FOUND) {
				return json ?: JSONObject()
			}
			val error = json?.getStringOrNull("error") ?: response.message
			val hint = json?.getStringOrNull("hint")
			throw SauceTrackApiException(
				response.code,
				"SauceTrack: ${response.code} $error" + if (hint.isNullOrBlank()) "" else " ($hint)",
				candidates = if (error == "ambiguous_title" || error == "title_not_found") {
					parseCandidates(json)
				} else {
					emptyList()
				},
			)
		}
		return json ?: JSONObject()
	}

	private suspend fun fetchList(force: Boolean = false): List<JSONObject> {
		val cached = listCache
		if (!force && cached != null && System.currentTimeMillis() - cached.first < LIST_CACHE_MS) {
			return cached.second
		}
		val items = execute(Request.Builder().url("$API_URL/list").get().build())
			.optJSONArray("items") ?: JSONArray()
		val list = items.mapJSONNotNull { it }
		// Every list entry also teaches us its work-id mapping (recovery after reinstall/restore)
		list.forEach { entry -> entry.getStringOrNull("workId")?.let { rememberWorkId(it) } }
		listCache = System.currentTimeMillis() to list
		return list
	}

	private suspend fun listEntry(workId: String, force: Boolean = false): JSONObject? =
		fetchList(force).firstOrNull { it.getStringOrNull("workId") == workId }

	private suspend fun upsert(
		workId: String,
		status: String,
		progress: Int,
		score: Float?,
		notes: String,
	): JSONObject {
		val body = JSONObject()
			.put("workId", workId)
			.put("status", status)
			.put("progress", progress)
			.put("score", score?.let { (it * 2).roundToInt() / 2.0 } ?: JSONObject.NULL)
			.put("notes", notes)
		val item = execute(postJson("$API_URL/list", body)).getJSONObject("item")
		listCache = null
		return item
	}

	private suspend fun saveEntry(
		mangaId: Long,
		targetId: Long,
		json: JSONObject,
	): ScrobblingEntity {
		val entity = ScrobblingEntity(
			scrobbler = ScrobblerService.SAUCETRACK.id,
			id = targetId.toInt(),
			mangaId = mangaId,
			targetId = targetId,
			status = json.getStringOrNull("status"),
			chapter = json.optDouble("progress", 0.0).toInt(),
			comment = json.getStringOrNull("notes"),
			rating = (json.optDouble("score", 0.0).toFloat() / RATING_MAX).coerceIn(0f, 1f),
		)
		db.getScrobblingDao().upsert(entity)
		return entity
	}

	// --- work id <-> target id mapping ---

	private fun rememberWorkId(workId: String): Long {
		val targetId = workId.toTargetId()
		storage["work_id:$targetId"] = workId
		return targetId
	}

	private suspend fun workIdOf(targetId: Long): String? {
		storage["work_id:$targetId"]?.let { return it }
		// Mapping lost (reinstall / restored backup): rebuild it from the list, if the entry is there.
		runCatching { fetchList(force = true) }
		return storage["work_id:$targetId"]
	}

	private fun seriesUrl(workId: String): String =
		"$SITE_URL/series/" + URLEncoder.encode(workId, "UTF-8")

	private fun String.toTargetId(): Long {
		val digest = MessageDigest.getInstance("SHA-256").digest(toByteArray(Charsets.UTF_8))
		var value = 0L
		for (i in 0 until 8) {
			value = (value shl 8) or (digest[i].toLong() and 0xFF)
		}
		return (value and Long.MAX_VALUE).takeIf { it != 0L } ?: 1L
	}
}

/** Matcher hints sent to SauceTracker search/bind (server names: author, totalChapters, synopsis). */
data class SauceMatchHints(
	val title: String,
	val author: String? = null,
	val totalChapters: Int? = null,
	val synopsis: String? = null,
)

/** Server could not auto-match: [candidates] are for the user to pick from. */
class AmbiguousMatchException(val candidates: List<ScrobblerManga>) :
	IOException("SauceTracker: ambiguous title, ${candidates.size} candidates")
