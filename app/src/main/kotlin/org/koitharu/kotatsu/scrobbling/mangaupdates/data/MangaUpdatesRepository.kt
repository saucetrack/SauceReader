package org.koitharu.kotatsu.scrobbling.mangaupdates.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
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
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

private const val API_URL = "https://api.mangaupdates.com/v1"
private const val SITE_URL = "https://www.mangaupdates.com"
private const val SEARCH_PER_PAGE = 25
private const val RATING_MAX = 10f

/**
 * MangaUpdates (api.mangaupdates.com/v1) as a tracker, following its public OpenAPI spec.
 *
 * Auth is username/password -> session token (PUT /account/login); only the token is stored,
 * never the password. Reading state lives in the user's system lists (read/wish/complete/
 * unfinished/hold), addressed by list_id from GET /lists; chapter/volume progress is the list
 * item's status. Ratings are separate (PUT/GET/DELETE /series/{id}/rating, 0..10). The API has
 * no per-entry comment or start/finish dates, so those are not written.
 *
 * Comics only: search results whose type is Novel are dropped.
 */
@Singleton
class MangaUpdatesRepository @Inject constructor(
	@ScrobblerType(ScrobblerService.MANGAUPDATES) okHttp: OkHttpClient,
	@ScrobblerType(ScrobblerService.MANGAUPDATES) storage: ScrobblerStorage,
	db: MangaDatabase,
) : BaseScrobblerRepository(ScrobblerService.MANGAUPDATES, okHttp, storage, db) {

	/** System list type ("read", "wish", …) -> list_id, learned from GET /lists. */
	@Volatile
	private var listIds: Map<String, Int>? = null

	/** No OAuth: sign-in is the username/password screen. */
	override val oauthUrl: String
		get() = SITE_URL

	override suspend fun authorize(code: String?) {
		// The auth screen hands over "username;password" (the Kitsu pattern); the password is
		// used for this one login call and never stored.
		val credentials = code?.split(';', limit = 2)
		check(credentials != null && credentials.size == 2 && credentials.all { it.isNotBlank() }) {
			"MangaUpdates sessions cannot be refreshed; sign in again"
		}
		val body = JSONObject()
			.put("username", credentials[0].trim())
			.put("password", credentials[1])
		val response = execute(putJson("$API_URL/account/login", body))
		val token = response.optJSONObject("context")?.getStringOrNull("session_token")
			?: throw IOException("MangaUpdates login did not return a session token")
		storage.accessToken = token
		storage.refreshToken = null
		listIds = null
		try {
			loadUser()
		} catch (e: Exception) {
			storage.clear()
			throw e
		}
	}

	override suspend fun loadUser(): ScrobblerUser {
		val profile = execute(Request.Builder().url("$API_URL/account/profile").get().build())
		return ScrobblerUser(
			id = profile.optLong("user_id"),
			nickname = profile.getStringOrNull("username") ?: "MangaUpdates",
			avatar = null,
			service = ScrobblerService.MANGAUPDATES,
		).also { storage.user = it }
	}

	override suspend fun deleteRate(entity: ScrobblingEntity) {
		execute(postJson("$API_URL/lists/series/delete", JSONArray().put(entity.targetId)))
	}

	override suspend fun findManga(query: String, offset: Int, type: ScrobblerMangaType): List<ScrobblerManga> {
		if (query.isBlank()) return emptyList()
		val body = JSONObject()
			.put("search", query)
			.put("stype", "title")
			.put("page", offset / SEARCH_PER_PAGE + 1)
			.put("perpage", SEARCH_PER_PAGE)
		val results = execute(postJson("$API_URL/series/search", body))
			.optJSONArray("results") ?: JSONArray()
		return results.mapJSONNotNull { hit ->
			val record = hit.optJSONObject("record") ?: return@mapJSONNotNull null
			// Comics only: MangaUpdates also catalogues novels.
			if (record.getStringOrNull("type") == "Novel") return@mapJSONNotNull null
			val id = record.optLong("series_id").takeIf { it > 0 } ?: return@mapJSONNotNull null
			val title = record.getStringOrNull("title") ?: return@mapJSONNotNull null
			ScrobblerManga(
				id = id,
				name = title,
				altName = hit.getStringOrNull("hit_title")?.takeIf { it != title },
				cover = record.optJSONObject("image")?.optJSONObject("url")?.getStringOrNull("thumb"),
				url = record.getStringOrNull("url") ?: "$SITE_URL/series/$id",
				isBestMatch = isTitleMatch(query, listOf(title, hit.getStringOrNull("hit_title"))),
				kind = record.getStringOrNull("type"),
				year = record.getStringOrNull("year")?.toIntOrNull(),
				chapters = record.optInt("latest_chapter").takeIf { it > 0 },
				primaryTitles = listOfNotNull(title, hit.getStringOrNull("hit_title")).distinct(),
				titles = listOfNotNull(title, hit.getStringOrNull("hit_title")).distinct(),
			)
		}
	}

	override suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		val record = execute(Request.Builder().url("$API_URL/series/$id").get().build())
		return ScrobblerMangaInfo(
			id = id,
			name = record.getStringOrNull("title") ?: id.toString(),
			cover = record.optJSONObject("image")?.optJSONObject("url")?.getStringOrNull("original").orEmpty(),
			url = record.getStringOrNull("url") ?: "$SITE_URL/series/$id",
			descriptionHtml = record.getStringOrNull("description").orEmpty(),
			// Latest released chapter, which for ongoing series is not a final total
			totalChapters = record.optInt("latest_chapter").takeIf { it > 0 } ?: 0,
		)
	}

	override suspend fun createRate(mangaId: Long, scrobblerMangaId: Long): Boolean {
		listItem(scrobblerMangaId)?.let {
			saveEntry(mangaId, scrobblerMangaId, it, ratingOf(scrobblerMangaId))
			return true
		}
		// Placeholder list/progress; linkManga writes the real ones right after for new entries.
		val item = JSONObject()
			.put("series", JSONObject().put("id", scrobblerMangaId))
			.put("list_id", listIdOf("wish"))
			.put("status", JSONObject().put("volume", 0).put("chapter", 0))
		execute(postJson("$API_URL/lists/series", JSONArray().put(item)))
		val created = checkNotNull(listItem(scrobblerMangaId)) {
			"MangaUpdates did not add the series to the list"
		}
		saveEntry(mangaId, scrobblerMangaId, created, rating = 0f)
		return false
	}

	override suspend fun refreshRate(entity: ScrobblingEntity): ScrobblingEntity {
		val item = checkNotNull(listItem(entity.targetId)) {
			"Title is not in the MangaUpdates lists"
		}
		return saveEntry(entity.mangaId, entity.targetId, item, ratingOf(entity.targetId))
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, chapter: Int) {
		val current = requireEntity(mangaId)
		val item = listItem(current.targetId)
		val volume = item?.optJSONObject("status")?.optInt("volume") ?: 0
		// Reading a wish-listed title moves it to the reading list.
		val listType = when {
			chapter > 0 && (current.status == null || current.status == "wish") -> "read"
			else -> current.status ?: "read"
		}
		updateListItem(current.targetId, listType, volume, chapter)
		saveLocal(mangaId, current.targetId, listType, chapter, current.rating)
	}

	override suspend fun updateRate(
		rateId: Int,
		mangaId: Long,
		rating: Float,
		status: String?,
		comment: String?, // MangaUpdates list items have no comment field
		setStartDate: Boolean, // …and no start/finish dates
		chapter: Int?,
	) {
		val current = requireEntity(mangaId)
		val item = listItem(current.targetId)
		val volume = item?.optJSONObject("status")?.optInt("volume") ?: 0
		val listType = status ?: current.status ?: "read"
		val newChapter = chapter ?: current.chapter
		updateListItem(current.targetId, listType, volume, newChapter)
		// rating arrives already scaled to 0..10 by the scrobbler; 0 means unrated
		if (rating > 0f) {
			val score = (rating * 10).roundToInt() / 10.0
			execute(putJson("$API_URL/series/${current.targetId}/rating", JSONObject().put("rating", score)))
		} else {
			execute(
				Request.Builder().url("$API_URL/series/${current.targetId}/rating").delete().build(),
				allowNotFound = true,
			)
		}
		saveLocal(mangaId, current.targetId, listType, newChapter, rating / RATING_MAX)
	}

	// --- API plumbing ---

	private class MangaUpdatesApiException(val code: Int, message: String) : IOException(message)

	private fun postJson(url: String, body: Any): Request = Request.Builder()
		.url(url)
		.post(body.toString().toRequestBody("application/json".toMediaType()))
		.build()

	private fun putJson(url: String, body: JSONObject): Request = Request.Builder()
		.url(url)
		.put(body.toString().toRequestBody("application/json".toMediaType()))
		.build()

	/** Runs [request] and returns the JSON body, turning {status, reason} errors into exceptions. */
	private suspend fun execute(request: Request, allowNotFound: Boolean = false): JSONObject {
		val response = okHttp.newCall(request).await()
		val text = response.use { it.body.string() }
		val json = runCatching { JSONObject(text) }.getOrNull()
		if (!response.isSuccessful) {
			if (allowNotFound && response.code == HttpURLConnection.HTTP_NOT_FOUND) {
				return json ?: JSONObject()
			}
			val reason = json?.getStringOrNull("reason") ?: response.message
			throw MangaUpdatesApiException(response.code, "MangaUpdates: ${response.code} $reason")
		}
		return json ?: JSONObject()
	}

	/** The user's list item for [seriesId], or null when it is in no list. */
	private suspend fun listItem(seriesId: Long): JSONObject? {
		val response = okHttp.newCall(
			Request.Builder().url("$API_URL/lists/series/$seriesId").get().build(),
		).await()
		val text = response.use { it.body.string() }
		if (response.code == HttpURLConnection.HTTP_NOT_FOUND) return null
		if (!response.isSuccessful) {
			val reason = runCatching { JSONObject(text).getStringOrNull("reason") }.getOrNull()
			throw MangaUpdatesApiException(response.code, "MangaUpdates: ${response.code} ${reason ?: response.message}")
		}
		return runCatching { JSONObject(text) }.getOrNull()
	}

	private suspend fun ratingOf(seriesId: Long): Float {
		val response = okHttp.newCall(
			Request.Builder().url("$API_URL/series/$seriesId/rating").get().build(),
		).await()
		val text = response.use { it.body.string() }
		if (!response.isSuccessful) return 0f
		val rating = runCatching { JSONObject(text).optDouble("rating", 0.0) }.getOrDefault(0.0)
		return (rating.toFloat() / RATING_MAX).coerceIn(0f, 1f)
	}

	private suspend fun updateListItem(seriesId: Long, listType: String, volume: Int, chapter: Int) {
		val item = JSONObject()
			.put("series", JSONObject().put("id", seriesId))
			.put("list_id", listIdOf(listType))
			.put("status", JSONObject().put("volume", volume).put("chapter", chapter))
		execute(postJson("$API_URL/lists/series/update", JSONArray().put(item)))
	}

	/** list_id for a system list [type], from GET /lists (cached for the session). */
	private suspend fun listIdOf(type: String): Int {
		listIds?.get(type)?.let { return it }
		val response = okHttp.newCall(Request.Builder().url("$API_URL/lists").get().build()).await()
		val text = response.use { it.body.string() }
		if (!response.isSuccessful) {
			throw MangaUpdatesApiException(response.code, "MangaUpdates: ${response.code} ${response.message}")
		}
		val lists = runCatching { JSONArray(text) }.getOrNull() ?: JSONArray()
		val ids = HashMap<String, Int>()
		for (i in 0 until lists.length()) {
			val list = lists.optJSONObject(i) ?: continue
			val listType = list.getStringOrNull("type") ?: continue
			ids[listType] = list.optInt("list_id")
		}
		listIds = ids
		return ids[type] ?: throw IOException("MangaUpdates list \"$type\" not found")
	}

	private suspend fun saveEntry(
		mangaId: Long,
		targetId: Long,
		item: JSONObject,
		rating: Float,
	): ScrobblingEntity {
		val entity = ScrobblingEntity(
			scrobbler = ScrobblerService.MANGAUPDATES.id,
			id = targetId.toInt(),
			mangaId = mangaId,
			targetId = targetId,
			status = item.getStringOrNull("list_type"),
			chapter = item.optJSONObject("status")?.optInt("chapter") ?: 0,
			comment = null,
			rating = rating.coerceIn(0f, 1f),
		)
		db.getScrobblingDao().upsert(entity)
		return entity
	}

	private suspend fun saveLocal(
		mangaId: Long,
		targetId: Long,
		listType: String,
		chapter: Int,
		rating: Float,
	) {
		db.getScrobblingDao().upsert(
			ScrobblingEntity(
				scrobbler = ScrobblerService.MANGAUPDATES.id,
				id = targetId.toInt(),
				mangaId = mangaId,
				targetId = targetId,
				status = listType,
				chapter = chapter,
				comment = null,
				rating = rating.coerceIn(0f, 1f),
			),
		)
	}
}
