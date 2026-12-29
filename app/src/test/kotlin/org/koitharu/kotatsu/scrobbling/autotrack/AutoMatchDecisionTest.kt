package org.koitharu.kotatsu.scrobbling.autotrack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga

class AutoMatchDecisionTest {

	private fun entry(
		id: Long,
		name: String,
		primary: List<String> = listOf(name),
		titles: List<String> = primary,
		author: String? = null,
	) = ScrobblerManga(
		id = id,
		name = name,
		altName = null,
		cover = null,
		url = "https://example.com/$id",
		isBestMatch = false,
		primaryTitles = primary,
		titles = titles,
		author = author,
	)

	@Test
	fun `single exact primary title is confident`() {
		val decision = decideAutoMatch(
			names = listOf("Nano Machine"),
			authors = emptySet(),
			results = listOf(
				entry(1, "Nano Machine"),
				entry(2, "Nano Machine: Origins"),
			),
		)
		assertTrue(decision is AutoMatchDecision.Confident)
		assertEquals(1L, (decision as AutoMatchDecision.Confident).target.id)
	}

	@Test
	fun `two exact titles need a pick`() {
		val decision = decideAutoMatch(
			names = listOf("Solo Leveling"),
			authors = emptySet(),
			results = listOf(entry(1, "Solo Leveling"), entry(2, "Solo Leveling")),
		)
		assertTrue(decision is AutoMatchDecision.NeedsPick)
		assertEquals(
			AutoTrackItem.Reason.AMBIGUOUS,
			(decision as AutoMatchDecision.NeedsPick).reason,
		)
	}

	@Test
	fun `synonym only match needs a pick`() {
		val decision = decideAutoMatch(
			names = listOf("Nano Machine"),
			authors = emptySet(),
			results = listOf(
				entry(
					1,
					"Anthology Collection",
					primary = listOf("Anthology Collection"),
					titles = listOf("Anthology Collection", "Nano Machine"),
				),
			),
		)
		assertTrue(decision is AutoMatchDecision.NeedsPick)
	}

	@Test
	fun `author conflict needs a pick`() {
		val decision = decideAutoMatch(
			names = listOf("Nano Machine"),
			authors = setOf("Han-Jung-Wol-Ya"),
			results = listOf(entry(1, "Nano Machine", author = "Someone Else")),
		)
		assertTrue(decision is AutoMatchDecision.NeedsPick)
	}

	@Test
	fun `author overlap stays confident`() {
		val decision = decideAutoMatch(
			names = listOf("Nano Machine"),
			authors = setOf("Han Jung Wol Ya"),
			results = listOf(entry(1, "Nano Machine", author = "Han-Jung-Wol-Ya")),
		)
		assertTrue(decision is AutoMatchDecision.Confident)
	}

	@Test
	fun `nothing related is not found`() {
		val decision = decideAutoMatch(
			names = listOf("Nano Machine"),
			authors = emptySet(),
			results = listOf(entry(1, "Completely Different Story")),
		)
		assertTrue(decision is AutoMatchDecision.NeedsPick)
		assertEquals(
			AutoTrackItem.Reason.NOT_FOUND,
			(decision as AutoMatchDecision.NeedsPick).reason,
		)
	}
}
