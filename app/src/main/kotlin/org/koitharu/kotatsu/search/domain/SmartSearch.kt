package org.koitharu.kotatsu.search.domain

import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.parsers.model.MangaChapter
import java.text.Normalizer
import kotlin.math.roundToLong

/** One copy of a story on one source, with what we know about its completeness/health. */
data class SmartSearchCopy(
	val item: MangaListModel,
	/** Known chapter count, or null when not fetched yet. */
	val chapterCount: Int?,
	/** Source recently failed (search/details/Cloudflare): never surfaces first. */
	val isUnhealthy: Boolean,
	val isPinnedSource: Boolean,
)

/** Same story across sources: [best] shown open first, [others] collapsed ranked best-to-worst. */
data class SmartSearchGroup(
	val key: String,
	val title: String,
	val copies: List<SmartSearchCopy>,
) {
	val best: SmartSearchCopy get() = copies.first()
	val others: List<SmartSearchCopy> get() = copies.drop(1)
}

object SmartSearch {

	/**
	 * How complete a copy is, without scanlator inflation: multi-scanlator sources
	 * list every chapter once per scanlator (Nano Machine: 2429 entries for ~344
	 * chapters). Count unique chapter numbers within the best single
	 * branch/scanlator stream instead of the raw list length.
	 */
	fun uniqueChapterCount(chapters: List<MangaChapter>?): Int? {
		if (chapters.isNullOrEmpty()) return null
		val bestStream = chapters
			.groupBy { it.branch ?: it.scanlator ?: "" }
			.values
			.maxOf { stream ->
				val numbered = stream
					.filter { it.number > 0f }
					.distinctBy { (it.number * 1000f).roundToLong() }
					.size
				val unnumbered = stream
					.filter { it.number <= 0f }
					.distinctBy { it.url.ifBlank { it.title.orEmpty() } }
					.size
				numbered + unnumbered
			}
		return bestStream.takeIf { it > 0 }
	}

	fun normalizeTitle(title: String): String {
		val decomposed = Normalizer.normalize(title, Normalizer.Form.NFD)
		return decomposed
			.replace(Regex("\\p{Mn}+"), "")
			.lowercase()
			.replace(Regex("[^a-z0-9]+"), " ")
			.trim()
			.replace(Regex("\\s+"), " ")
	}

	/**
	 * Groups copies of the same story across sources. Ranking inside a group:
	 * healthy sources before unhealthy, then most chapters first (unknown counts last),
	 * then pinned sources, then rating. Groups matching the query exactly come first.
	 */
	fun group(
		copies: List<SmartSearchCopy>,
		query: String,
	): List<SmartSearchGroup> {
		val normalizedQuery = normalizeTitle(query)
		return copies
			.distinctBy { it.item.id }
			.groupBy { normalizeTitle(it.item.title) }
			.entries
			.filter { it.key.isNotEmpty() }
			.map { (key, groupCopies) ->
				val ranked = groupCopies.sortedWith(
					// Health first: an unhealthy copy never ranks first (or above any
					// healthy copy) however many chapters it claims to have.
					compareBy<SmartSearchCopy> { it.isUnhealthy }
						.thenByDescending { it.chapterCount?.takeIf { c -> c > 0 } ?: -1 }
						.thenByDescending { it.isPinnedSource }
						.thenByDescending { it.item.manga.rating },
				)
				SmartSearchGroup(key = key, title = ranked.first().item.title, copies = ranked)
			}
			.sortedWith(
				compareByDescending<SmartSearchGroup> { it.key == normalizedQuery }
					.thenByDescending { it.key.startsWith(normalizedQuery) && normalizedQuery.isNotEmpty() }
					.thenBy { it.best.isUnhealthy }
					.thenByDescending { it.best.chapterCount?.takeIf { c -> c > 0 } ?: -1 }
					.thenByDescending { it.copies.size },
			)
	}
}
