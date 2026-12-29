package org.koitharu.kotatsu.mihon

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.SManga
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.ContentWarning
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.mihon.model.normalizeUploadDate
import org.koitharu.kotatsu.mihon.model.storedChapterDate
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.mihon.model.toManga
import org.koitharu.kotatsu.mihon.model.toSManga
import org.koitharu.kotatsu.parsers.model.ContentRating

class MihonDataConvertersTest {

	@Test
	fun `nsfw extension does not mark every manga adult`() {
		val manga = SManga.create().apply {
			url = "/safe-title"
			title = "Safe title"
			genre = "Action, Comedy"
		}

		assertNull(manga.toManga(source(ContentWarning.NSFW)).contentRating)
	}

	@Test
	fun `adult title genre still marks manga adult`() {
		val manga = SManga.create().apply {
			url = "/adult-title"
			title = "Adult title"
			genre = "Romance, 18+"
		}

		assertEquals(ContentRating.ADULT, manga.toManga(source(ContentWarning.NSFW)).contentRating)
	}

	@Test
	fun `alternative titles survive the trip to the app and back`() {
		val manga = SManga.create().apply {
			url = "/title"
			title = "Title"
			altTitles = listOf("Second\nname", " ", "title", "Third")
		}.toManga(source(ContentWarning.SAFE))

		assertEquals(listOf("Second name", "Third"), manga.altTitles.toList())
		assertEquals(listOf("Second name", "Third"), manga.toEntity().toManga(emptySet(), null).toSManga().altTitles)
		assertEquals(emptySet<String>(), manga.copy(altTitles = emptySet()).toEntity().toManga(emptySet(), null).altTitles)
	}

	@Test
	fun `upload date unit detected by magnitude`() {
		// Fixed "now": 2026-12-29T12:00:00Z. Target date: 2026-08-28T00:00:00Z.
		val now = 1_798_545_600_000L
		val target = 1_787_875_200_000L
		assertEquals(target, normalizeUploadDate(target, now)) // millis
		assertEquals(target, normalizeUploadDate(target / 1000L, now)) // seconds
		assertEquals(target, normalizeUploadDate(target * 1000L, now)) // micros
		assertEquals(target, normalizeUploadDate(target * 1_000_000L, now)) // nanos
	}

	@Test
	fun `implausible upload dates are unknown`() {
		val now = 1_798_545_600_000L
		assertEquals(0L, normalizeUploadDate(0L, now))
		assertEquals(0L, normalizeUploadDate(-1L, now))
		// Future placeholder beyond the one-day time-zone allowance.
		assertEquals(0L, normalizeUploadDate(now + 7L * 86_400_000L, now))
		assertEquals(0L, normalizeUploadDate((now + 7L * 86_400_000L) / 1000L, now))
		// Within a day ahead (time zones) still shows.
		assertEquals(now + 3_600_000L, normalizeUploadDate(now + 3_600_000L, now))
		// Pre-2000 garbage.
		assertEquals(0L, normalizeUploadDate(123_456_789L, now))
	}

	@Test
	fun `stored chapter date backfills by url then scanlator and number`() {
		val now = 1_798_545_600_000L
		val date = 1_787_875_200_000L
		fun stored(url: String, number: Float, scanlator: String?, uploadDate: Long) = MangaChapter(
			id = url.hashCode().toLong(), title = "Chapter $number", number = number, volume = 0,
			url = url, scanlator = scanlator, uploadDate = uploadDate, branch = scanlator,
			source = UnknownMangaSource,
		)
		// MangaGeko shape: single scanlator, chapter URL changed, stored date in seconds.
		val geko = listOf(stored("/old/ch-67", 67f, null, date / 1000L))
		assertEquals(date, storedChapterDate(geko, "/new/ch-67", null, 67f, now))
		// Multi-scanlator: same number, pick that scanlator's date, not another's.
		val multi = listOf(
			stored("/alpha/67", 67f, "Alpha", date),
			stored("/dusk/67", 67f, "Dusk", date - 86_400_000L),
		)
		assertEquals(date - 86_400_000L, storedChapterDate(multi, "/changed/67", "Dusk", 67f, now))
		// Ambiguous number with no scanlator match: no guess. Future stored date: ignored.
		assertEquals(0L, storedChapterDate(multi, "/changed/67", null, 67f, now))
		assertEquals(0L, storedChapterDate(listOf(stored("/x/1", 1f, null, now + 7L * 86_400_000L)), "/x/1", null, 1f, now))
	}

	private fun source(contentWarning: ContentWarning) = MihonMangaSource(
		catalogueSource = object : CatalogueSource {
			override val id = 1L
			override val name = "Test"
			override val lang = "en"
			override val supportsLatest = false
		},
		pkgName = "test.extension",
		contentWarning = contentWarning,
	)
}
