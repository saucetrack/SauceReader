package org.koitharu.kotatsu.scrobbling.saucetrack.data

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
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerType
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

private const val SITE_URL = "https://saucetracker.vercel.app"
private const val RECOMMEND_CACHE_MS = 30 * 60 * 1000L

data class SauceRecommendation(
	val workId: String,
	val title: String,
	val coverUrl: String?,
	val subtitle: String?,
	val reason: String?,
)

data class SauceListEntry(
	val workId: String,
	val status: String?,
	val progress: Int,
	val score: Double?,
)

data class SauceSeriesInfo(
	val workId: String,
	val title: String,
	val altTitles: List<String>,
	val coverUrl: String?,
	val authors: List<String>,
	val subtype: String?,
	val chapters: Int?,
)

/**
 * SauceTracker calls that sit outside the scrobbler contract: recommendations for Browse and
 * the raw list/series reads library import needs. Auth rides the same qualified client (and
 * stored API key) as [SauceTrackRepository]; recommendations also work signed out.
 */
@Singleton
class SauceTrackerExtraApi @Inject constructor(
	@ScrobblerType(ScrobblerService.SAUCETRACK) private val okHttp: OkHttpClient,
	@ScrobblerType(ScrobblerService.SAUCETRACK) private val storage: ScrobblerStorage,
	private val db: MangaDatabase,
) {

	val isAuthorized: Boolean
		get() = storage.accessToken != null

	@Volatile
	private var recommendCache: Pair<Long, List<SauceRecommendation>>? = null

	/**
	 * POST /api/recommend for comics, seeded with the locally linked SauceTracker ids and
	 * scores when there are any (signed-out / nothing linked still returns trending picks).
	 * Callers treat any failure as "no rail": this never surfaces an error in Browse.
	 */
	suspend fun recommendations(limit: Int = 18): List<SauceRecommendation> {
		recommendCache?.let { (at, items) ->
			if (System.currentTimeMillis() - at < RECOMMEND_CACHE_MS) return items
		}
		val tracked = JSONArray()
		for (entity in db.getScrobblingDao().findAllOf(ScrobblerService.SAUCETRACK.id)) {
			val workId = workIdFor(entity.targetId) ?: continue
			val entry = JSONObject().put("workId", workId)
			if (entity.rating > 0f) {
				entry.put("score", (entity.rating * 10f).toDouble())
			}
			tracked.put(entry)
		}
		val body = JSONObject()
			.put("section", "comics")
			.put("limit", limit)
			.put("tracked", tracked)
		val json = execute(
			Request.Builder()
				.url("$SITE_URL/api/recommend")
				.post(body.toString().toRequestBody("application/json".toMediaType()))
				.build(),
		)
		val items = (json.optJSONArray("items") ?: JSONArray()).mapJSONNotNull { row ->
			val item = row.optJSONObject("item") ?: row
			val workId = item.getStringOrNull("id") ?: item.getStringOrNull("workId")
				?: return@mapJSONNotNull null
			val title = item.getStringOrNull("title") ?: return@mapJSONNotNull null
			val genres = item.optJSONArray("genres")?.let { arr ->
				(0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
			}.orEmpty()
			SauceRecommendation(
				workId = workId,
				title = title,
				coverUrl = item.getStringOrNull("thumb")?.takeIf { it.isNotBlank() }
					?: item.getStringOrNull("cover")?.takeIf { it.isNotBlank() },
				subtitle = listOfNotNull(
					item.getStringOrNull("subtype")?.replace('-', ' '),
					genres.firstOrNull(),
				).joinToString(" · ").takeIf { it.isNotBlank() },
				reason = row.optJSONArray("reasons")?.optString(0)?.takeIf { it.isNotBlank() },
			)
		}
		recommendCache = System.currentTimeMillis() to items
		return items
	}

	/** The signed-in user's whole SauceTracker list (work ids only; titles come from [series]). */
	suspend fun fetchList(): List<SauceListEntry> {
		val json = execute(Request.Builder().url("$SITE_URL/api/v1/list").get().build())
		return (json.optJSONArray("items") ?: JSONArray()).mapJSONNotNull { item ->
			val workId = item.getStringOrNull("workId") ?: return@mapJSONNotNull null
			SauceListEntry(
				workId = workId,
				status = item.getStringOrNull("status"),
				progress = item.optDouble("progress", 0.0).toInt(),
				score = item.optDouble("score", Double.NaN).takeUnless { it.isNaN() || it <= 0.0 },
			).also { targetIdFor(workId) }
		}
	}

	suspend fun series(workId: String): SauceSeriesInfo? {
		val url = "$SITE_URL/api/v1/series?id=" + URLEncoder.encode(workId, "UTF-8")
		val item = execute(Request.Builder().url(url).get().build())
			.optJSONObject("item") ?: return null
		val title = item.getStringOrNull("title") ?: return null
		val altTitles = item.optJSONArray("altTitles")?.let { arr ->
			(0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
		}.orEmpty()
		val authors = item.optJSONArray("authors")?.let { arr ->
			(0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
		}.orEmpty()
		return SauceSeriesInfo(
			workId = workId,
			title = title,
			altTitles = (listOfNotNull(
				item.getStringOrNull("nativeTitle"),
				item.getStringOrNull("romanizedTitle"),
			) + altTitles).distinct(),
			coverUrl = item.getStringOrNull("thumb")?.takeIf { it.isNotBlank() }
				?: item.getStringOrNull("cover")?.takeIf { it.isNotBlank() },
			authors = authors,
			subtype = item.getStringOrNull("subtype"),
			chapters = item.optInt("chapters").takeIf { it > 0 }
				?: item.optInt("latestChapter").takeIf { it > 0 },
		)
	}

	/**
	 * The scrobbling tables key remote entries by Long; SauceTrackRepository derives that id as
	 * a stable hash of the work id and keeps the work id in storage next to it. Import needs the
	 * same derivation to link an entry it found by work id, so it is repeated here exactly.
	 */
	fun targetIdFor(workId: String): Long {
		val digest = MessageDigest.getInstance("SHA-256").digest(workId.toByteArray(Charsets.UTF_8))
		var value = 0L
		for (i in 0 until 8) {
			value = (value shl 8) or (digest[i].toLong() and 0xFF)
		}
		val targetId = (value and Long.MAX_VALUE).takeIf { it != 0L } ?: 1L
		storage["work_id:$targetId"] = workId
		return targetId
	}

	fun workIdFor(targetId: Long): String? = storage["work_id:$targetId"]

	fun seriesUrl(workId: String): String =
		"$SITE_URL/series/" + URLEncoder.encode(workId, "UTF-8")

	private suspend fun execute(request: Request): JSONObject {
		val response = okHttp.newCall(request).await()
		val text = response.use { it.body.string() }
		val json = runCatching { JSONObject(text) }.getOrNull()
		if (!response.isSuccessful) {
			val error = json?.getStringOrNull("error") ?: response.message
			throw IOException("SauceTracker: ${response.code} $error")
		}
		return json ?: JSONObject()
	}
}
