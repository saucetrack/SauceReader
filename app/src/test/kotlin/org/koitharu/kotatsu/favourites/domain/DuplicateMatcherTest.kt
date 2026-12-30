package org.koitharu.kotatsu.favourites.domain

import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.parsers.model.Manga

class DuplicateMatcherTest {

	private fun manga(
		id: Long,
		title: String,
		altTitles: Set<String> = emptySet(),
		authors: Set<String> = emptySet(),
		description: String? = null,
		coverUrl: String? = null,
	) = Manga(
		id = id, title = title, altTitles = altTitles, url = "/$id",
		publicUrl = "https://example.com/$id", rating = -1f, contentRating = null,
		coverUrl = coverUrl, tags = emptySet(), state = null, authors = authors,
		description = description, source = UnknownMangaSource,
	)

	@Test
	fun `ZE pair - Instant-Kill vs Insta-Kill with alt titles is suggested`() {
		val geko = manga(
			1,
			"Thrown into Murim with an Instant-Kill Skill",
			altTitles = setOf("Dropped Into the Murim with an Instant-Kill Skill"),
			description = "Yeon Sowol, a Korean high school senior, had always been confident " +
				"in one thing: his academic abilities. On the long-awaited day of the college " +
				"entrance exam, the bus taking him to the examination center plunged off the road.",
		)
		val dot = manga(
			2,
			"Thrown into Murim With an Insta-Kill Skill",
			altTitles = setOf("즉사기 들고 무림에 떨어지다"),
			authors = setOf("Aengmusae", "Oneuldoyo", "J.key"),
			description = "Yeon Sowol, a South Korean high school senior, was confident in one " +
				"thing: studying. On the day of the long-awaited college entrance exam, the bus " +
				"taking him to the examination center plunged off the road.",
		)
		assertTrue(
			DuplicateMatcher.confidence(geko, dot) >= DuplicateMatcher.SUGGEST_THRESHOLD,
		)
	}

	@Test
	fun `alt title exact match across sources is suggested`() {
		val a = manga(1, "I Fell Into the Martial World with an Instant Kill Skill")
		val b = manga(
			2,
			"Thrown into Murim with an Instant-Kill Skill",
			altTitles = setOf("I Fell Into the Martial World with an Instant Kill Skill"),
		)
		assertTrue(DuplicateMatcher.confidence(a, b) >= DuplicateMatcher.SUGGEST_THRESHOLD)
	}

	@Test
	fun `sequel extending a short title is not suggested`() {
		val a = manga(1, "Solo Leveling", authors = setOf("Chugong"))
		val b = manga(2, "Solo Leveling: Ragnarok", authors = setOf("Chugong"))
		assertTrue(DuplicateMatcher.confidence(a, b) < DuplicateMatcher.SUGGEST_THRESHOLD)
	}

	@Test
	fun `different instalment numbers are not suggested`() {
		val a = manga(1, "The Boxer 2")
		val b = manga(2, "The Boxer 3")
		assertTrue(DuplicateMatcher.confidence(a, b) < DuplicateMatcher.SUGGEST_THRESHOLD)
	}

	@Test
	fun `unrelated titles are not suggested`() {
		val a = manga(1, "Nano Machine", authors = setOf("Han-Jung-Wol-Ya"))
		val b = manga(2, "Return of the Frozen Player", authors = setOf("JerryM"))
		assertTrue(DuplicateMatcher.confidence(a, b) < DuplicateMatcher.SUGGEST_THRESHOLD)
	}

	@Test
	fun `same author alone never suggests - one author many works`() {
		val a = manga(1, "Nano Machine", authors = setOf("Han-Jung-Wol-Ya"))
		val b = manga(2, "Absolute Sword Sense", authors = setOf("Han-Jung-Wol-Ya"))
		assertTrue(DuplicateMatcher.confidence(a, b) < DuplicateMatcher.SUGGEST_THRESHOLD)
	}

	@Test
	fun `similar title but conflicting author and description is held back`() {
		val a = manga(
			1,
			"Dragon King Warrior",
			authors = setOf("Alpha One"),
			description = "A chef travels through coastal villages cooking seafood for " +
				"fishermen while searching for his missing sister and a stolen recipe book.",
		)
		val b = manga(
			2,
			"Dragon King Warriors",
			authors = setOf("Beta Two"),
			description = "Mecha pilots defend an orbital colony against rogue machines " +
				"using experimental neural links and salvaged reactor cores from derelict ships.",
		)
		assertTrue(DuplicateMatcher.confidence(a, b) < DuplicateMatcher.SUGGEST_THRESHOLD)
	}
}
