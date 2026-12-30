package org.koitharu.kotatsu.backup.local.domain

import android.content.Context
import android.net.Uri
import androidx.annotation.CheckResult
import androidx.documentfile.provider.DocumentFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okio.buffer
import okio.sink
import okio.source
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import java.util.Date
import javax.inject.Inject

/**
 * Where periodical backups land. A folder the user picked through SAF wins; with none picked
 * (or its permission lost) backups fall back to the app's own backup folder, so simply turning
 * periodic backups on works without a folder-picking step first. Retention ([trim]) applies
 * the same either way.
 */
class ExternalBackupStorage @Inject constructor(
	@ApplicationContext private val context: Context,
	private val settings: AppSettings,
) {

	suspend fun list(): List<BackupFile> = runInterruptible(Dispatchers.IO) {
		val root = getSafRootOrNull()
		if (root != null) {
			root.listFiles().mapNotNull { df ->
				val name = df.name ?: return@mapNotNull null
				if (!df.isFile || !df.canRead()) return@mapNotNull null
				val date = BackupUtils.parseBackupDateTime(name) ?: return@mapNotNull null
				BackupFile(uri = df.uri, dateTime = date)
			}.sortedDescending()
		} else {
			getInternalDir().listFiles().orEmpty().mapNotNull { file ->
				if (!file.isFile || !file.canRead()) return@mapNotNull null
				val date = BackupUtils.parseBackupDateTime(file.name) ?: return@mapNotNull null
				BackupFile(uri = Uri.fromFile(file), dateTime = date)
			}.sortedDescending()
		}
	}

	suspend fun listOrNull(): List<BackupFile>? = runCatchingCancellable {
		list()
	}.onFailure { e ->
		e.printStackTraceDebug()
	}.getOrNull()

	suspend fun put(file: File): Uri = runInterruptible(Dispatchers.IO) {
		val root = getSafRootOrNull()
		if (root != null) {
			val out = checkNotNull(
				root.createFile(BackupUtils.MIME_TYPE, file.name),
			) { "Cannot create target backup file" }
			checkNotNull(context.contentResolver.openOutputStream(out.uri, "wt")).sink().use { sink ->
				file.source().buffer().use { src ->
					src.readAll(sink)
				}
			}
			out.uri
		} else {
			val destination = uniqueInternalFile(file)
			// The worker writes its temp file into this same folder, so usually the backup is
			// already exactly where it belongs and there is nothing to copy.
			if (destination.canonicalFile != file.canonicalFile) {
				file.source().buffer().use { src ->
					destination.sink().buffer().use { sink ->
						src.readAll(sink)
					}
				}
			}
			Uri.fromFile(destination)
		}
	}

	@CheckResult
	suspend fun delete(victim: BackupFile): Boolean = runInterruptible(Dispatchers.IO) {
		if (victim.uri.scheme == "file") {
			victim.uri.path?.let { File(it).delete() } ?: false
		} else {
			val df = DocumentFile.fromSingleUri(context, victim.uri)
			df != null && df.delete()
		}
	}

	suspend fun getLastBackupDate(): Date? = listOrNull()?.maxOfOrNull { it.dateTime }

	suspend fun trim(maxCount: Int): Boolean {
		if (maxCount == Int.MAX_VALUE) return false
		val list = listOrNull() ?: return false
		if (list.size <= maxCount) return false
		var result = false
		for (i in maxCount until list.size) {
			if (delete(list[i])) {
				result = true
			}
		}
		return result
	}

	/** The SAF folder, or null when none is picked or it is no longer writable (fallback applies). */
	private fun getSafRootOrNull(): DocumentFile? {
		val uri = settings.periodicalBackupDirectory ?: return null
		return DocumentFile.fromTreeUri(context, uri)?.takeIf { it.canWrite() }
	}

	private fun getInternalDir(): File = BackupUtils.getAppBackupDir(context).apply { mkdirs() }

	/**
	 * [file] itself when it already sits in the internal folder under a free name, otherwise a
	 * free name there. The disambiguating suffix goes before the timestamp token so
	 * [BackupUtils.parseBackupDateTime] still reads the name.
	 */
	private fun uniqueInternalFile(file: File): File {
		val dir = getInternalDir()
		var candidate = File(dir, file.name)
		if (!candidate.exists() || candidate.canonicalFile == file.canonicalFile) {
			return candidate
		}
		val stem = file.name.substringBeforeLast('_', file.name)
		val rest = file.name.removePrefix(stem)
		var index = 1
		do {
			candidate = File(dir, "$stem-$index$rest")
			index++
		} while (candidate.exists() && candidate.canonicalFile != file.canonicalFile)
		return candidate
	}
}
