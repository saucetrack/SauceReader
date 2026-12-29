package org.koitharu.kotatsu.settings.sources.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultExtensionStoreTest {

	@Test
	fun `seeds Keiyoushi when no store configured`() {
		val seeded = ExtensionStoreRegistryState().withDefaultExtensionStoreSeeded(alreadySeeded = false)
		assertEquals(1, seeded.stores.size)
		assertEquals(DEFAULT_EXTENSION_STORE_URL, seeded.stores.single().indexUrl)
		assertTrue(seeded.stores.single().enabled)
	}

	@Test
	fun `does not reseed after user removed every store`() {
		val seeded = ExtensionStoreRegistryState().withDefaultExtensionStoreSeeded(alreadySeeded = true)
		assertTrue(seeded.stores.isEmpty())
	}

	@Test
	fun `never duplicates Keiyoushi under old stub url`() {
		val existing = ExtensionStoreRegistryState(
			stores = listOf(
				ExtensionStoreRecord(
					id = "old",
					indexUrl = "https://keiyoushi.github.io/extensions/index.min.json",
					name = "Keiyoushi",
				),
			),
		)
		assertEquals(existing, existing.withDefaultExtensionStoreSeeded(alreadySeeded = false))
	}

	@Test
	fun `keeps user stores untouched`() {
		val existing = ExtensionStoreRegistryState(
			stores = listOf(
				ExtensionStoreRecord(id = "u", indexUrl = "https://example.com/index.pb", name = "Mine"),
			),
		)
		assertEquals(existing, existing.withDefaultExtensionStoreSeeded(alreadySeeded = false))
	}
}
