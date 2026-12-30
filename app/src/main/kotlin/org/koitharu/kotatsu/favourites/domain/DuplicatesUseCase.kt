package org.koitharu.kotatsu.favourites.domain

import dagger.Reusable
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.favourites.data.FavouriteMangaWithCategories
import org.koitharu.kotatsu.favourites.data.toManga
import org.koitharu.kotatsu.list.domain.ReadingProgress.Companion.PROGRESS_NONE
import org.koitharu.kotatsu.local.data.isEpub
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject

/**
 * A favourite that looks like the manga the user is about to add.
 *
 * @param chaptersCount chapters stored for it locally, or 0 when its details were never fetched
 * @param categories titles of the favourite categories it currently sits in
 * @param progress how far it has been read, in 0..1, or [PROGRESS_NONE] when it was never opened
 * @param canReplace false when migrating onto it would be meaningless — local/imported entries have
 * no remote counterpart to re-key against
 */
class MangaDuplicate(
	val manga: Manga,
	val chaptersCount: Int,
	val categories: List<String>,
	val progress: Float,
	val canReplace: Boolean,
)

/**
 * One set of favourites that look like the same series, from [DuplicatesUseCase.scanLibrary].
 * Entries are ordered keeper-first: the copy worth keeping (furthest read, then most chapters)
 * leads, but the user always confirms — and can pick a different keeper — before anything merges.
 *
 * @param hasSharedTracker true when at least two entries are linked to the same remote tracker
 * entry, which is proof rather than a title guess
 */
class DuplicateGroup(
	val entries: List<MangaDuplicate>,
	val hasSharedTracker: Boolean,
	/** Weakest link that formed the group, 0..100; 100 for shared-tracker proof. */
	val confidence: Int = 100,
) {

	/** Stable identity for UI state while the group is on screen. */
	val key: String
		get() = entries.map { it.manga.id }.sorted().joinToString(",")
}

/**
 * Finds favourites that are probably the same series as [manga], ported from mihon's
 * `GetDuplicateLibraryManga`. Two independent signals:
 *
 * 1. **Titles** — a loose SQL net (see [org.koitharu.kotatsu.favourites.data.FavouritesDao.findSimilar])
 *    refined here against titles normalized down to letters and digits, so `One Piece`, `one-piece`
 *    and `One Piece!` all collapse together. Matching is bidirectional, unlike mihon's one-way
 *    `LIKE '%new%'`, and alternative titles count on both sides.
 * 2. **Trackers** — anything linked to the same remote entry on the same tracker, whatever its title.
 *    Rarely fires for a brand new manga (it usually has no tracker link yet) but catches re-adds.
 *
 * Either way the two must be the same kind of work: prose only ever matches prose and comics only
 * ever match comics, keyed off [isEpub] so novel sources and imported EPUBs are treated alike.
 */
@Reusable
class DuplicatesUseCase @Inject constructor(
	private val db: MangaDatabase,
	private val mangaRepositoryFactory: MangaRepository.Factory,
) {

	suspend operator fun invoke(manga: Manga): List<MangaDuplicate> {
		val titles = manga.allTitles()
		val found = HashMap<Long, MutableList<FavouriteMangaWithCategories>>()
		val favouritesDao = db.getFavouritesDao()
		for (title in titles) {
			val query = title.lowercase()
			if (query.length < MIN_QUERY_LENGTH) {
				continue
			}
			for (row in favouritesDao.findSimilar(manga.id, query)) {
				found.getOrPut(row.manga.id) { ArrayList(1) }.add(row)
			}
		}
		val normalizedTitles = titles.mapNotNullTo(HashSet()) {
			it.normalizeTitle().takeIf { s -> s.length >= MIN_NORMALIZED_LENGTH }
		}
		val matched = HashMap<Long, List<FavouriteMangaWithCategories>>(found.size)
		for ((id, rows) in found) {
			if (rows.first().toManga().matchesAnyOf(normalizedTitles)) {
				matched[id] = rows
			}
		}
		// Tracker links bypass the title check entirely — a shared remote entry is proof enough.
		val linkedIds = db.getScrobblingDao().findLinkedMangaIds(manga.id).filterNot { it in matched }
		if (linkedIds.isNotEmpty()) {
			for ((id, rows) in favouritesDao.findByIds(linkedIds).groupBy { it.manga.id }) {
				matched[id] = rows
			}
		}
		if (matched.isEmpty()) {
			return emptyList()
		}
		val chaptersDao = db.getChaptersDao()
		val historyDao = db.getHistoryDao()
		val isIncomingProse = manga.isEpub
		return matched.values.mapNotNull { rows ->
			val existing = rows.first().toManga()
			// A novel and a manga of the same name are different works, never duplicates of each other.
			if (existing.isEpub != isIncomingProse) {
				return@mapNotNull null
			}
			MangaDuplicate(
				manga = existing,
				chaptersCount = chaptersDao.count(existing.id),
				categories = rows.mapNotNull { row ->
					row.categories.singleOrNull()?.takeIf { it.deletedAt == 0L }?.title
				}.distinct(),
				progress = historyDao.find(existing.id)?.percent ?: PROGRESS_NONE,
				// Local/imported entries have no remote counterpart to re-key against.
				canReplace = !existing.source.isLocal && !manga.source.isLocal,
			)
		}.sortedByDescending { it.chaptersCount }
	}

	/**
	 * Library-wide version of [invoke]: every favourite grouped with the ones that look like the
	 * same series, for the merge-duplicates sheet. Suggestions only — nothing here merges.
	 *
	 * Grouping is stricter than the add-time check, because a wrong group invites merging two
	 * different series: pairs must clear [DuplicateMatcher.SUGGEST_THRESHOLD] (fuzzy title/alt-title
	 * tokens plus author, description and cover signals, with sequel and numbering guards), and
	 * prose never groups with comics. A shared tracker link groups regardless of title, same as
	 * [invoke]. Groups are transitive — if A matches B by title and B matches C by tracker, all
	 * three are one group — so the user sees the whole tangle at once. Suggestions only: the user
	 * confirms every merge.
	 */
	suspend fun scanLibrary(): List<DuplicateGroup> {
		val rowsByManga = db.getFavouritesDao().findAllWithCategories().groupBy { it.manga.id }
		if (rowsByManga.size < 2) {
			return emptyList()
		}
		val mangaById = rowsByManga.mapValues { (_, rows) -> rows.first().toManga() }
		val unionFind = UnionFind(mangaById.keys)
		// Candidate pairs via an inverted index over title/author tokens, so a large library
		// never pays for all-pairs comparison. Very common tokens carry no signal and are skipped.
		val pairConfidence = HashMap<Pair<Long, Long>, Int>()
		val tokenIndex = HashMap<String, MutableList<Long>>()
		for (manga in mangaById.values) {
			for (token in DuplicateMatcher.indexTokens(manga) + DuplicateMatcher.descriptionIndexTokens(manga)) {
				tokenIndex.getOrPut(token) { ArrayList() }.add(manga.id)
			}
		}
		val maxTokenFrequency = maxOf(20, mangaById.size / 20)
		val candidatePairs = HashSet<Pair<Long, Long>>()
		for (ids in tokenIndex.values) {
			if (ids.size < 2 || ids.size > maxTokenFrequency) {
				continue
			}
			for (i in ids.indices) {
				for (j in i + 1 until ids.size) {
					candidatePairs.add(minOf(ids[i], ids[j]) to maxOf(ids[i], ids[j]))
				}
			}
		}
		for ((idA, idB) in candidatePairs) {
			val a = mangaById.getValue(idA)
			val b = mangaById.getValue(idB)
			if (a.isEpub != b.isEpub) {
				continue
			}
			val confidence = DuplicateMatcher.confidence(a, b)
			if (confidence >= DuplicateMatcher.SUGGEST_THRESHOLD) {
				pairConfidence[idA to idB] = confidence
				unionFind.union(idA, idB)
			}
		}
		// Shared tracker links: same remote entry on the same tracker.
		val trackerLinkedIds = HashSet<Long>()
		val linksByTarget = db.getScrobblingDao().findAllLinks()
			.filter { it.mangaId in mangaById }
			.groupBy { it.scrobbler to it.targetId }
		for (links in linksByTarget.values) {
			val ids = links.map { it.mangaId }.distinct()
			if (ids.size < 2) {
				continue
			}
			// Still split by kind: a prose and a comic entry linked to one tracker record are a
			// linking mistake to surface separately, not a merge to offer.
			for ((_, sameKind) in ids.groupBy { mangaById.getValue(it).isEpub }) {
				if (sameKind.size < 2) {
					continue
				}
				trackerLinkedIds.addAll(sameKind)
				for (id in sameKind.drop(1)) {
					unionFind.union(sameKind.first(), id)
				}
			}
		}
		val groupedIds = mangaById.keys.groupBy { unionFind.find(it) }.values.filter { it.size >= 2 }
		if (groupedIds.isEmpty()) {
			return emptyList()
		}
		val chaptersDao = db.getChaptersDao()
		val historyDao = db.getHistoryDao()
		return groupedIds.map { ids ->
			val entries = ids.map { id ->
				val manga = mangaById.getValue(id)
				MangaDuplicate(
					manga = manga,
					chaptersCount = chaptersDao.count(id),
					categories = rowsByManga.getValue(id).mapNotNull { row ->
						row.categories.singleOrNull()?.takeIf { it.deletedAt == 0L }?.title
					}.distinct(),
					progress = historyDao.find(id)?.percent ?: PROGRESS_NONE,
					canReplace = !manga.source.isLocal,
				)
			}.sortedWith(
				compareByDescending<MangaDuplicate> { it.progress }
					.thenByDescending { it.chaptersCount }
					.thenBy { it.manga.source.isLocal },
			)
			val hasSharedTracker = ids.count { it in trackerLinkedIds } >= 2
			DuplicateGroup(
				entries = entries,
				hasSharedTracker = hasSharedTracker,
				confidence = if (hasSharedTracker) {
					100
				} else {
					pairConfidence.entries
						.filter { (pair, _) -> pair.first in ids && pair.second in ids }
						.minOfOrNull { it.value } ?: 100
				},
			)
		}.sortedBy { it.entries.first().manga.title.lowercase() }
	}

	/**
	 * Chapters known for [manga] without asking the network, or `null` when nothing is stored yet.
	 * Used to show a count immediately while [fetchChaptersCount] catches up.
	 */
	suspend fun getLocalChaptersCount(manga: Manga): Int? {
		manga.chapters?.let { return it.size }
		return db.getChaptersDao().count(manga.id).takeIf { it > 0 }
	}

	/**
	 * Chapter count straight from the source. Returns null on any failure — the chapter-difference
	 * arrows are a nicety, never worth surfacing an error over.
	 */
	suspend fun fetchChaptersCount(manga: Manga): Int? = runCatchingCancellable {
		mangaRepositoryFactory.create(manga.source).getDetails(manga).chapters?.size
	}.getOrNull()

	private fun Manga.matchesAnyOf(normalizedTitles: Set<String>): Boolean {
		for (candidate in allTitles()) {
			val normalized = candidate.normalizeTitle()
			if (normalized.length < MIN_NORMALIZED_LENGTH) {
				continue
			}
			if (normalizedTitles.any { it.contains(normalized) || normalized.contains(it) }) {
				return true
			}
		}
		return false
	}

	private fun Manga.allTitles(): List<String> = buildList(altTitles.size + 1) {
		add(title)
		addAll(altTitles)
	}.filter { it.isNotBlank() }

	private fun String.normalizeTitle() = buildString(length) {
		for (c in this@normalizeTitle) {
			if (c.isLetterOrDigit()) {
				append(c.lowercaseChar())
			}
		}
	}

	/** Disjoint-set over favourite ids, so title and tracker matches chain into one group. */
	private class UnionFind(ids: Collection<Long>) {

		private val parent = HashMap<Long, Long>(ids.size).apply {
			for (id in ids) {
				put(id, id)
			}
		}

		fun find(id: Long): Long {
			var root = id
			while (parent.getValue(root) != root) {
				root = parent.getValue(root)
			}
			var current = id
			while (parent.getValue(current) != root) {
				val next = parent.getValue(current)
				parent[current] = root
				current = next
			}
			return root
		}

		fun union(a: Long, b: Long) {
			val rootA = find(a)
			val rootB = find(b)
			if (rootA != rootB) {
				parent[rootB] = rootA
			}
		}
	}

	private companion object {

		/** Below this the SQL `instr` net stops being selective and matches most of the library. */
		const val MIN_QUERY_LENGTH = 3

		/** Same idea after normalization, one higher because punctuation is gone by then. */
		const val MIN_NORMALIZED_LENGTH = 4
	}
}
