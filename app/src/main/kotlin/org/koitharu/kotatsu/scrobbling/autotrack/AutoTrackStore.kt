package org.koitharu.kotatsu.scrobbling.autotrack

import android.content.Context
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.scrobbling.bulk.BulkTrackCandidate
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Auto-track-on-favourite state: the background queue plus the "needs your pick" list, in one
 * JSON file shared by the worker and the settings screens (same approach as BulkTrackStore,
 * kept out of the database because every synced table needs Google Drive triggers).
 */
@Singleton
class AutoTrackStore @Inject constructor(
	@ApplicationContext context: Context,
) {

	private val file = File(context.filesDir, "auto_track.json")
	private val mutex = Mutex()
	private val json = Json { ignoreUnknownKeys = true }
	private var isLoaded = false
	private val _state = MutableStateFlow(AutoTrackState())
	val state: StateFlow<AutoTrackState> = _state.asStateFlow()

	suspend fun load() = mutex.withLock { ensureLoaded() }

	suspend fun update(transform: (AutoTrackState) -> AutoTrackState) = mutex.withLock {
		ensureLoaded()
		val updated = transform(_state.value)
		if (updated != _state.value) {
			_state.value = updated
			write(updated)
		}
	}

	private suspend fun ensureLoaded() {
		if (isLoaded) return
		_state.value = withContext(Dispatchers.IO) {
			runCatching {
				if (file.exists()) json.decodeFromString<AutoTrackState>(file.readText()) else AutoTrackState()
			}.onFailure { it.printStackTraceDebug() }.getOrDefault(AutoTrackState())
		}
		isLoaded = true
	}

	private suspend fun write(state: AutoTrackState) = withContext(Dispatchers.IO) {
		runCatching {
			val tmp = File(file.path + ".tmp")
			tmp.writeText(json.encodeToString(state))
			tmp.renameTo(file)
		}.onFailure { it.printStackTraceDebug() }
	}
}

@Serializable
data class AutoTrackState(
	/** Waiting for the background worker, oldest first. */
	val queue: List<AutoTrackItem> = emptyList(),
	/** Ambiguous or unmatched: waits for the user to pick, never guessed. */
	val needsPick: List<AutoTrackItem> = emptyList(),
)

@Serializable
data class AutoTrackItem(
	val mangaId: Long,
	/** [ScrobblerService.id] this item tracks on. */
	val service: Int,
	val title: String,
	val coverUrl: String?,
	val addedAt: Long = System.currentTimeMillis(),
	/** Failed attempts so far; the worker retries with backoff, then parks it in needs-pick. */
	val attempts: Int = 0,
	/** Candidates for the picker, when the matcher found close rivals. */
	val candidates: List<BulkTrackCandidate> = emptyList(),
	/** Why it needs a pick, for the list subtitle. */
	val reason: Reason? = null,
) {

	enum class Reason {
		/** Several entries could be this comic; picking one would be a guess. */
		AMBIGUOUS,

		/** No confident match on the tracker. */
		NOT_FOUND,

		/** The tracker entry is already linked to another library title. */
		DUPLICATE,

		/** Auto-track kept failing (network/server); manual tracking still works. */
		FAILED,
	}
}

/** A comic that just landed in favourites, before per-tracker fan-out. */
data class AutoTrackSeed(val mangaId: Long, val title: String, val coverUrl: String?)

fun Manga.toAutoTrackSeed() = AutoTrackSeed(id, title, coverUrl)

/**
 * Fans a favourites add out to every tracker the user opted in for, and kicks the sequential
 * background worker. Cheap and non-blocking: callers (favourites, backup restore) never wait
 * on the network. Already-queued or already-needs-pick pairs are not duplicated.
 */
@Singleton
class AutoTrackEnqueuer @Inject constructor(
	private val store: AutoTrackStore,
	private val settings: AppSettings,
	private val workManager: WorkManager,
	private val db: MangaDatabase,
) {

	/** @return how many (comic, tracker) pairs were newly queued. */
	suspend fun enqueue(
		seeds: Collection<AutoTrackSeed>,
		onlyServices: Collection<ScrobblerService>? = null,
	): Int {
		if (seeds.isEmpty()) return 0
		val services = ScrobblerService.entries.filter {
			settings.isAutoTrackOnFavouriteEnabled(it) && (onlyServices == null || it in onlyServices)
		}
		if (services.isEmpty()) return 0
		var addedCount = 0
		store.update { state ->
			val known = (state.queue + state.needsPick).mapTo(HashSet()) { it.mangaId to it.service }
			val fresh = ArrayList<AutoTrackItem>()
			for (seed in seeds.distinctBy { it.mangaId }) {
				for (service in services) {
					if ((seed.mangaId to service.id) !in known) {
						fresh += AutoTrackItem(
							mangaId = seed.mangaId,
							service = service.id,
							title = seed.title,
							coverUrl = seed.coverUrl,
						)
					}
				}
			}
			addedCount = fresh.size
			if (fresh.isNotEmpty()) state.copy(queue = state.queue + fresh) else state
		}
		// Start the worker whenever anything is queued, not only when this call added
		// items: already-queued pairs (dedupe) must not sit forever if an earlier run
		// was cancelled or exhausted its retries before draining them.
		if (store.state.value.queue.isNotEmpty()) {
			AutoTrackWorker.start(workManager)
		}
		return addedCount
	}

	/** Restarts draining if items are queued (e.g. Services screen opened after an update). */
	suspend fun resume() {
		store.load()
		if (store.state.value.queue.isNotEmpty()) {
			AutoTrackWorker.start(workManager)
		}
	}

	suspend fun enqueueMangas(mangas: Collection<Manga>) =
		enqueue(mangas.map { it.toAutoTrackSeed() })

	/**
	 * Queues every current favourite that is not yet tracked on [services] (default: every
	 * opted-in tracker) through the same queue, confidence gate and needs-pick list as new
	 * adds. Used by the "also track existing favourites?" prompt and the manual action.
	 * @return how many (comic, tracker) pairs were newly queued.
	 */
	suspend fun enqueueExistingFavourites(
		services: Collection<ScrobblerService>? = null,
	): Int {
		val targets = ScrobblerService.entries.filter {
			settings.isAutoTrackOnFavouriteEnabled(it) && (services == null || it in services)
		}
		if (targets.isEmpty()) return 0
		val favourites = db.getFavouritesDao().findAll()
			.distinctBy { it.manga.id }
			.map { AutoTrackSeed(it.manga.id, it.manga.title, it.manga.coverUrl) }
		val favouriteIds = favourites.mapTo(HashSet()) { it.mangaId }
		var queued = 0
		for (service in targets) {
			val linked = db.getScrobblingDao().findMangaIds(service.id).toHashSet()
			// Explicit rescan: needs-pick items for this tracker go back through the
			// matcher (it may have improved since they parked, e.g. bracketed titles).
			// Dismissed comics are gone from needs-pick, so they stay dismissed.
			var requeued = 0
			store.update { state ->
				val rescan = state.needsPick.filter {
					it.service == service.id && it.mangaId in favouriteIds && it.mangaId !in linked
				}
				requeued = rescan.size
				if (rescan.isEmpty()) {
					state
				} else {
					state.copy(
						queue = state.queue + rescan.map {
							it.copy(attempts = 0, candidates = emptyList(), reason = null)
						},
						needsPick = state.needsPick - rescan.toSet(),
					)
				}
			}
			queued += requeued
			queued += enqueue(
				favourites.filter { it.mangaId !in linked },
				onlyServices = listOf(service),
			)
		}
		if (store.state.value.queue.isNotEmpty()) {
			AutoTrackWorker.start(workManager)
		}
		return queued
	}
}
