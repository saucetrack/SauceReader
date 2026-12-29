package org.koitharu.kotatsu.mihon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnonymousChapterDatesTest {

	@Test
	fun `login cookies stripped, cf_clearance kept`() {
		assertEquals(
			"cf_clearance=abc",
			stripLoginCookies("session=xyz; cf_clearance=abc; theme=dark"),
		)
		assertEquals("cf_clearance=abc", stripLoginCookies("cf_clearance=abc"))
	}

	@Test
	fun `no clearance means no cookie header`() {
		assertNull(stripLoginCookies("session=xyz; theme=dark"))
		assertNull(stripLoginCookies(""))
		assertNull(stripLoginCookies(null))
	}

	@Test
	fun `nearly dateless detection`() {
		assertFalse(isNearlyDateless(emptyList()))
		assertTrue(isNearlyDateless(listOf(0L)))
		assertTrue(isNearlyDateless(listOf(0L, 0L, 0L)))
		assertFalse(isNearlyDateless(listOf(0L, 0L, 123L)))
		// 9 of 10 dateless counts, 8 of 10 does not.
		assertTrue(isNearlyDateless(List(9) { 0L } + 123L))
		assertFalse(isNearlyDateless(List(8) { 0L } + listOf(123L, 456L)))
	}

	@Test
	fun `host matching covers subdomains and parent`() {
		assertTrue(hostMatches("mangageko.com", "mangageko.com"))
		assertTrue(hostMatches("mangageko.com", "api.mangageko.com"))
		assertTrue(hostMatches("api.mangageko.com", "mangageko.com"))
		assertFalse(hostMatches("mangageko.com", "notmangageko.com"))
		assertFalse(hostMatches("mangageko.com", "mangageko.com.evil.example"))
	}
}
