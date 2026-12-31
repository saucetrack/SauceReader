package org.koitharu.kotatsu.reader.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ChapterLimitBackoffTest {

	@Test
	fun batCaveLimitMessage() {
		val error = IOException("Chapter limit reached, try again in 10 minutes")
		assertTrue(ChapterLimitBackoff.isLimitError(error))
		assertTrue(ChapterLimitBackoff.recordFailure(42L, error))
		assertTrue(ChapterLimitBackoff.isCoolingDown(42L))
		ChapterLimitBackoff.clear(42L)
		assertFalse(ChapterLimitBackoff.isCoolingDown(42L))
	}

	@Test
	fun ordinaryErrorsDoNotCoolDown() {
		val error = IOException("Connection reset")
		assertFalse(ChapterLimitBackoff.isLimitError(error))
		assertFalse(ChapterLimitBackoff.recordFailure(43L, error))
		assertFalse(ChapterLimitBackoff.isCoolingDown(43L))
	}
}
