package org.koitharu.kotatsu.backup

import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.gzip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.koitharu.kotatsu.backup.model.MihonBackup
import org.koitharu.kotatsu.backup.model.MihonBackupChapter
import org.koitharu.kotatsu.backup.model.MihonBackupManga
import org.koitharu.kotatsu.backup.model.MihonBackupTracking
import org.koitharu.kotatsu.core.exceptions.BadBackupFormatException

class MihonBackupDecodeTest {

	private fun syntheticBackup() = MihonBackup(
		backupManga = listOf(
			MihonBackupManga(
				source = 123456789L,
				url = "/manga/nano-machine",
				title = "Nano Machine",
				chapters = listOf(
					MihonBackupChapter(url = "/chapter/1", name = "Chapter 1", read = true),
					MihonBackupChapter(url = "/chapter/2", name = "Chapter 2"),
				),
				// syncId 2 = AniList, removed in SauceReader: must parse and be skipped, not abort.
				tracking = listOf(
					MihonBackupTracking(syncId = 2, libraryId = 42, mediaId = 12345),
					MihonBackupTracking(syncId = 7, libraryId = 43, mediaId = 67890),
				),
				favorite = true,
			),
		),
	)

	@Test
	fun `gzip tachibk payload decodes`() {
		val proto = ProtoBuf.encodeToByteArray(MihonBackup.serializer(), syntheticBackup())
		val gzipped = java.io.ByteArrayOutputStream().also { out ->
			java.util.zip.GZIPOutputStream(out).use { it.write(proto) }
		}.toByteArray()
		val decoded = MihonBackupManager.decodeBytes(gzipped)
		assertEquals(1, decoded.backupManga.size)
		assertEquals("Nano Machine", decoded.backupManga[0].title)
		assertEquals(2, decoded.backupManga[0].chapters.size)
		assertEquals(2, decoded.backupManga[0].tracking.size)
	}

	@Test
	fun `plain protobuf payload decodes`() {
		val proto = ProtoBuf.encodeToByteArray(MihonBackup.serializer(), syntheticBackup())
		val decoded = MihonBackupManager.decodeBytes(proto)
		assertEquals("Nano Machine", decoded.backupManga[0].title)
	}

	@Test
	fun `garbage payload is rejected as bad backup`() {
		assertThrows(BadBackupFormatException::class.java) {
			MihonBackupManager.decodeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 1, 2, 3))
		}
		assertThrows(BadBackupFormatException::class.java) {
			MihonBackupManager.decodeBytes(byteArrayOf(1))
		}
	}
}
