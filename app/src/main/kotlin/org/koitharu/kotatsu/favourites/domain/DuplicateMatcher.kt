package org.koitharu.kotatsu.favourites.domain

import org.koitharu.kotatsu.parsers.model.Manga
import kotlin.math.min

/**
 * Confidence (0..100) that two favourites are the same series, for the merge-duplicates scan.
 *
 * Exact normalized titles are only the strongest case, not the only one: sources routinely
 * retitle the same work ("Thrown into Murim with an Instant-Kill Skill" vs "…Insta-Kill Skill",
 * alt "Dropped Into the Murim…"), so titles are compared token by token with fuzzy token
 * matching (prefix and small edit distance), alternative titles count on both sides, and author,
 * description and cover agreement adjust the score. Guards keep sequels and same-name different
 * works out: differing numbers cap the score, a short title that is merely a subset of a longer
 * one ("Solo Leveling" vs "Solo Leveling: Ragnarok") is capped below the suggestion threshold,
 * and conflicting authors / unrelated descriptions penalize.
 *
 * This only ever *suggests* — merging still needs the user's confirmation.
 */
object DuplicateMatcher {

	/** At or above this, a pair is suggested in the merge-duplicates sheet. */
	const val SUGGEST_THRESHOLD = 72

	fun confidence(a: Manga, b: Manga): Int {
		val titlesA = a.allTitles()
		val titlesB = b.allTitles()
		var titleSim = 0.0
		var subsetExtra = false
		var exact = false
		for (ta in titlesA) {
			for (tb in titlesB) {
				if (ta.normalize() == tb.normalize() && ta.normalize().length >= 4) {
					exact = true
				}
				val tokensA = ta.tokens()
				val tokensB = tb.tokens()
				if (tokensA.isEmpty() || tokensB.isEmpty()) {
					continue
				}
				val sim = fuzzyDice(tokensA, tokensB)
				if (sim > titleSim) {
					titleSim = sim
					val smaller = if (tokensA.size <= tokensB.size) tokensA else tokensB
					val larger = if (tokensA.size <= tokensB.size) tokensB else tokensA
					subsetExtra = smaller.size <= 3 && larger.size > smaller.size &&
						smaller.all { token -> larger.any { tokensMatch(token, it) > 0.0 } }
				}
			}
		}
		if (exact) {
			titleSim = 1.0
			subsetExtra = false
		}
		// Differing numbers usually mean a different instalment ("… 2" vs "… 3").
		val numbersA = titlesA.flatMap { it.tokens() }.filter { it.all(Char::isDigit) }.toSet()
		val numbersB = titlesB.flatMap { it.tokens() }.filter { it.all(Char::isDigit) }.toSet()
		if (numbersA.isNotEmpty() && numbersB.isNotEmpty() && numbersA != numbersB && !exact) {
			return min((titleSim * 100).toInt(), 40)
		}

		val authorSim = authorSimilarity(a, b)
		val descSim = descriptionSimilarity(a, b)
		val coverSim = coverSimilarity(a, b)

		var score = titleSim * 100
		// Completely different titles need overwhelming other evidence.
		if (titleSim < 0.45 && !(descSim != null && descSim >= 0.6 && (authorSim ?: 0.0) >= 0.5)) {
			score = min(score, 60.0)
		}
		if (authorSim != null) {
			// Author is only weak support: one author writes many works, so it can
			// never carry a suggestion on its own.
			score += if (authorSim >= 0.5) 5 else if (authorSim > 0.0) 2 else -20
		}
		if (descSim != null) {
			score += when {
				descSim >= 0.5 -> 10
				descSim >= 0.3 -> 6
				descSim >= 0.15 -> 3
				descSim < 0.05 -> -10
				else -> 0
			}
		}
		if (coverSim != null && coverSim >= 0.8) {
			score += 10
		}
		val tagsA = a.tags.map { it.title.lowercase() }.toSet()
		val tagsB = b.tags.map { it.title.lowercase() }.toSet()
		if (tagsA.isNotEmpty() && tagsB.isNotEmpty()) {
			val overlap = tagsA.intersect(tagsB).size.toDouble() / min(tagsA.size, tagsB.size)
			if (overlap >= 0.5) {
				score += 2
			}
		}
		// A near-identical synopsis is strong evidence even when sources retitle completely,
		// unless the authors actively conflict.
		if (descSim != null && (authorSim == null || authorSim > 0.0)) {
			if (descSim >= 0.65) {
				score = maxOf(score, 78.0)
			} else if (descSim >= 0.5 && titleSim >= 0.35) {
				score = maxOf(score, 74.0)
			}
		}
		if (subsetExtra && !exact) {
			score = min(score, 68.0)
		}
		return score.toInt().coerceIn(0, 100)
	}

	/** Significant title tokens, for candidate generation in the library scan. */
	fun indexTokens(manga: Manga): Set<String> =
		manga.allTitles().flatMap { it.tokens() }.filter { it.length >= 3 }.toSet()

	fun authorTokens(manga: Manga): Set<String> =
		manga.authors.flatMap { it.tokens() }.filter { it.length >= 3 }.toSet()

	/** Distinctive description tokens, so retitled copies with matching synopses still pair up. */
	fun descriptionIndexTokens(manga: Manga): Set<String> =
		descriptionTokens(manga.description).filter { it.length >= 5 }.toSet()

	private fun Manga.allTitles(): List<String> =
		(listOf(title) + altTitles).filter { it.isNotBlank() }

	private fun String.normalize(): String = buildString(length) {
		for (c in this@normalize) {
			if (c.isLetterOrDigit()) {
				append(c.lowercaseChar())
			}
		}
	}

	private fun String.tokens(): List<String> =
		lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
			.filter { it.isNotEmpty() && it !in STOPWORDS && (it.length >= 2 || it.all(Char::isDigit)) }

	/** 1.0 exact, ~0.85 prefix ("insta"/"instant"), ~0.8 small typo, else 0. */
	private fun tokensMatch(a: String, b: String): Double {
		if (a == b) {
			return 1.0
		}
		if (min(a.length, b.length) >= 4 && (a.startsWith(b) || b.startsWith(a))) {
			return 0.85
		}
		val maxDistance = when {
			min(a.length, b.length) >= 8 -> 2
			min(a.length, b.length) >= 5 -> 1
			else -> 0
		}
		if (maxDistance > 0 && editDistance(a, b, maxDistance) <= maxDistance) {
			return 0.8
		}
		return 0.0
	}

	private fun fuzzyDice(a: List<String>, b: List<String>): Double {
		val used = BooleanArray(b.size)
		val usedA = BooleanArray(a.size)
		var matched = 0.0
		// Exact matches first so fuzzy ones cannot steal a token from an exact pair.
		for (pass in 0..1) {
			for ((index, token) in a.withIndex()) {
				if (usedA[index]) {
					continue
				}
				var bestIndex = -1
				var bestScore = 0.0
				for (i in b.indices) {
					if (used[i]) {
						continue
					}
					val score = tokensMatch(token, b[i])
					if (score > bestScore && (pass == 1 || score == 1.0)) {
						bestScore = score
						bestIndex = i
					}
				}
				if (bestIndex >= 0 && bestScore > 0.0) {
					used[bestIndex] = true
					usedA[index] = true
					matched += bestScore
				}
			}
		}
		return 2 * matched / (a.size + b.size)
	}

	private fun editDistance(a: String, b: String, limit: Int): Int {
		if (kotlin.math.abs(a.length - b.length) > limit) {
			return limit + 1
		}
		var previous = IntArray(b.length + 1) { it }
		for (i in 1..a.length) {
			val current = IntArray(b.length + 1)
			current[0] = i
			var rowMin = current[0]
			for (j in 1..b.length) {
				val cost = if (a[i - 1] == b[j - 1]) 0 else 1
				current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
				rowMin = min(rowMin, current[j])
			}
			if (rowMin > limit) {
				return limit + 1
			}
			previous = current
		}
		return previous[b.length]
	}

	private fun authorSimilarity(a: Manga, b: Manga): Double? {
		val tokensA = authorTokens(a)
		val tokensB = authorTokens(b)
		if (tokensA.isEmpty() || tokensB.isEmpty()) {
			return null
		}
		val overlap = tokensA.count { token -> tokensB.any { tokensMatch(token, it) > 0.0 } }
		return overlap.toDouble() / min(tokensA.size, tokensB.size)
	}

	private fun descriptionSimilarity(a: Manga, b: Manga): Double? {
		val tokensA = descriptionTokens(a.description)
		val tokensB = descriptionTokens(b.description)
		if (tokensA.size < 10 || tokensB.size < 10) {
			return null
		}
		return 2.0 * tokensA.intersect(tokensB).size / (tokensA.size + tokensB.size)
	}

	private fun descriptionTokens(description: String?): Set<String> {
		if (description.isNullOrBlank()) {
			return emptySet()
		}
		return description.replace(Regex("<[^>]+>"), " ")
			.tokens()
			.filter { it.length >= 4 }
			.toSet()
	}

	private fun coverSimilarity(a: Manga, b: Manga): Double? {
		val urlsA = listOfNotNull(a.coverUrl, a.largeCoverUrl).map { it.substringBefore('?') }
		val urlsB = listOfNotNull(b.coverUrl, b.largeCoverUrl).map { it.substringBefore('?') }
		if (urlsA.isEmpty() || urlsB.isEmpty()) {
			return null
		}
		if (urlsA.any { it in urlsB }) {
			return 1.0
		}
		val stemsA = urlsA.map { it.substringAfterLast('/').substringBefore('.') }.filter { it.length >= 12 }
		val stemsB = urlsB.map { it.substringAfterLast('/').substringBefore('.') }.filter { it.length >= 12 }
		return if (stemsA.any { it in stemsB }) 0.8 else 0.0
	}

	private val STOPWORDS = setOf(
		"a", "an", "the", "of", "to", "in", "on", "into", "with", "and", "or", "for",
		"my", "i", "is", "at", "by", "from", "as", "it", "its", "this", "that",
	)
}
