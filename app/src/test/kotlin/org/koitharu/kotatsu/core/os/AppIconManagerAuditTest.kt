package org.koitharu.kotatsu.core.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.ColorScheme
import org.koitharu.kotatsu.scrobbling.common.data.TrackerRateLimiter
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService

/**
 * Every theme/icon/tracker enum entry must have its map entries, so a missing
 * SAUCETRACK-style key fails the build instead of crashing Appearance on a phone.
 */
class AppIconManagerAuditTest {

	@Test
	fun `every color scheme has a themed icon`() {
		for (scheme in ColorScheme.entries) {
			assertTrue("Missing THEMED icon for $scheme", scheme in AppIconManager.THEMED)
			assertEquals(3, AppIconManager.THEMED.getValue(scheme).size)
		}
	}

	@Test
	fun `iconRes resolves for every icon scheme and mode`() {
		for (icon in AppIcon.entries) {
			for (scheme in ColorScheme.entries) {
				for (isDark in listOf(false, true)) {
					for (isOled in listOf(false, true)) {
						assertTrue(AppIconManager.iconRes(icon, scheme, isDark, isOled) != 0)
					}
				}
			}
		}
	}

	@Test
	fun `alias names only reference manifest aliases`() {
		for (scheme in ColorScheme.entries) {
			for (mode in 0..2) {
				val alias = AppIconManager.aliasName(AppIcon.THEMED, scheme, mode)
				if (scheme == ColorScheme.SAUCETRACK) {
					assertEquals("DEFAULT", alias)
				} else {
					assertTrue(alias.startsWith("THEME_${scheme.name}_"))
				}
			}
		}
	}

	@Test
	fun `every tracker service has rate limit config and unique id`() {
		for (service in ScrobblerService.entries) {
			TrackerRateLimiter.defaultConfigFor(service)
			assertTrue(service.titleResId != 0)
			assertTrue(service.iconResId != 0)
		}
		assertEquals(
			ScrobblerService.entries.size,
			ScrobblerService.entries.map { it.id }.distinct().size,
		)
	}
}
