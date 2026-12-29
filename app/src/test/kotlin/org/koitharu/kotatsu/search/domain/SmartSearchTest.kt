package org.koitharu.kotatsu.search.domain

import org.junit.Assert.assertEquals
import org.junit.Test
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter

class SmartSearchTest {

	private fun copy(id: Long, title: String, chapters: Int?, unhealthy: Boolean = false) = SmartSearchCopy(
		item = MangaGridModel(
			manga = Manga(
				id = id, title = title, altTitles = emptySet(), url = "/$id",
				publicUrl = "https://example.com/$id", rating = -1f, contentRating = null,
				coverUrl = null, tags = emptySet(), state = null, authors = emptySet(),
				source = UnknownMangaSource,
			),
			override = null, counter = 0, progress = null, isFavorite = false, isSaved = false,
		),
		chapterCount = chapters,
		isUnhealthy = unhealthy,
		isPinnedSource = false,
	)

	@Test
	fun `best copy first, rest ranked second best to worst`() {
		val groups = SmartSearch.group(
			listOf(
				copy(1, "Nano Machine", 40),
				copy(2, "Nano Machine!", 70),
				copy(3, "nano machine", 12),
				copy(4, "Other Story", 200),
			),
			query = "Nano Machine",
		)
		assertEquals("nano machine", groups.first().key)
		assertEquals(listOf(2L, 1L, 3L), groups.first().copies.map { it.item.id })
		assertEquals(2L, groups.first().best.item.id)
		assertEquals(listOf(1L, 3L), groups.first().others.map { it.item.id })
	}

	private fun chapter(number: Float, branch: String?) = MangaChapter(
		id = (branch.hashCode() * 100000L + (number * 10).toLong()),
		title = "Chapter $number",
		number = number,
		volume = 0,
		url = "/$branch/$number",
		scanlator = branch,
		uploadDate = 0L,
		branch = branch,
		source = UnknownMangaSource,
	)

	@Test
	fun `unique chapter count dedupes scanlator versions`() {
		// Nano Machine shape: 7 scanlators x 344 chapters must count ~344, not 2408.
		val branches = listOf("Alpha", "Asura", "Dusk", "MangaK", "Flame", "Reaper", "Void")
		val chapters = branches.flatMap { branch -> (1..344).map { chapter(it.toFloat(), branch) } }
		assertEquals(344, SmartSearch.uniqueChapterCount(chapters))
		// Best stream wins when scanlators are uneven, extras (.5) count once.
		val uneven = (1..344).map { chapter(it.toFloat(), "Alpha") } +
			(1..319).map { chapter(it.toFloat(), "Dusk") } +
			chapter(29.5f, "Alpha") + chapter(29.5f, "Dusk")
		assertEquals(345, SmartSearch.uniqueChapterCount(uneven))
		// No branch info: unique numbers overall; unknown/empty stays unknown.
		assertEquals(3, SmartSearch.uniqueChapterCount(listOf(chapter(1f, null), chapter(1f, null), chapter(2f, null), chapter(3f, null))))
		assertEquals(null, SmartSearch.uniqueChapterCount(emptyList()))
		assertEquals(null, SmartSearch.uniqueChapterCount(null))
	}

	@Test
	fun `unknown counts and unhealthy copies do not surface first`() {
		val groups = SmartSearch.group(
			listOf(
				copy(1, "Solo Leveling", null, unhealthy = true),
				copy(2, "Solo Leveling", 179),
				copy(3, "Solo Leveling", null),
			),
			query = "Solo Leveling",
		)
		assertEquals(2L, groups.first().best.item.id)
		assertEquals(1L, groups.first().copies.last().item.id)
	}
}
