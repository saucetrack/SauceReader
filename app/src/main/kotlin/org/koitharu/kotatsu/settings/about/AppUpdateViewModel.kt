package org.koitharu.kotatsu.settings.about

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.github.AppUpdateRepository
import org.koitharu.kotatsu.core.github.AppVersion
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.list.ui.model.ErrorState
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider

@HiltViewModel
class AppUpdateViewModel @Inject constructor(
	private val repository: AppUpdateRepository,
	@BaseHttpClient private val okHttpProvider: Provider<OkHttpClient>,
	@ApplicationContext private val context: Context,
) : BaseViewModel() {

	val nextVersion = repository.observeAvailableUpdate()
	val fetchError = MutableStateFlow<ErrorState?>(null)
	val isDownloading = MutableStateFlow(false)
	val downloadProgress = MutableStateFlow(-1f)

	/** Human-readable download failure; the dock shows it with retry + GitHub fallback. */
	val downloadError = MutableStateFlow<String?>(null)
	val installIntent = MutableStateFlow<Intent?>(null)
	val onDownloadDone = MutableEventFlow<Intent>()

	private var downloadJob: Job? = null

	@Volatile
	private var currentCall: Call? = null

	init {
		if (nextVersion.value == null) {
			fetchUpdate()
		}
	}

	fun fetchUpdate() {
		launchLoadingJob(Dispatchers.Default) {
			fetchError.value = null
			runCatchingCancellable {
				repository.fetchUpdate()
			}.onFailure {
				fetchError.value = it.toErrorState()
			}
		}
	}

	/**
	 * Downloads the APK directly instead of through Android's DownloadManager.
	 * DownloadManager could sit in PENDING/PAUSED indefinitely (queued behind other
	 * downloads, waiting on a network policy, or a same-named file already in the
	 * public Downloads folder from an earlier attempt) while the screen showed an
	 * indeterminate spinner with no reason and no way out but cancel. A direct
	 * download reports real progress, resumes a partial file, times out on a stall,
	 * verifies the size, and surfaces any failure with a retry.
	 */
	fun startDownload() {
		if (isDownloading.value) return
		val version = nextVersion.value ?: return
		downloadJob?.cancel()
		downloadJob = launchLoadingJob(Dispatchers.IO) {
			isDownloading.value = true
			downloadError.value = null
			installIntent.value = null
			try {
				val apk = downloadApk(version)
				val intent = buildInstallIntent(apk)
				installIntent.value = intent
				downloadProgress.value = 1f
				onDownloadDone.call(intent)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				downloadError.value = e.message?.takeIf { it.isNotBlank() }
					?: context.getString(R.string.error_occurred)
			} finally {
				currentCall = null
				isDownloading.value = false
			}
		}
	}

	fun cancelDownload() {
		currentCall?.cancel()
		downloadJob?.cancel()
		downloadJob = null
		isDownloading.value = false
		downloadProgress.value = -1f
		downloadError.value = null
		installIntent.value = null
	}

	private fun downloadApk(version: AppVersion): File {
		val directory = File(context.cacheDir, "app_update").apply { mkdirs() }
		val destination = File(directory, "SauceReader-v${version.name}.apk")
		if (version.apkSize > 0L && destination.length() == version.apkSize) {
			return destination
		}
		// A partial file from an earlier attempt resumes; anything oversized restarts.
		var existing = destination.length()
		if (version.apkSize > 0L && existing > version.apkSize) {
			destination.delete()
			existing = 0L
		}
		downloadProgress.value = if (version.apkSize > 0L && existing > 0L) {
			(existing.toFloat() / version.apkSize).coerceIn(0f, 1f)
		} else {
			-1f
		}
		val request = Request.Builder()
			.url(version.apkUrl)
			.header("User-Agent", "SauceReader/${BuildConfig.VERSION_NAME} (Android)")
			.apply {
				if (existing > 0L) header("Range", "bytes=$existing-")
			}
			.build()
		// A stalled connection must fail visibly instead of spinning forever:
		// 30s without bytes aborts, and the partial file stays for resume.
		val client = okHttpProvider.get().newBuilder()
			.readTimeout(30, TimeUnit.SECONDS)
			.callTimeout(10, TimeUnit.MINUTES)
			.build()
		val call = client.newCall(request)
		currentCall = call
		call.execute().use { response ->
			if (!response.isSuccessful) {
				throw IOException("Download failed (HTTP ${response.code})")
			}
			val append = existing > 0L && response.code == 206
			if (!append) existing = 0L
			val total = when {
				version.apkSize > 0L -> version.apkSize
				response.body.contentLength() > 0L -> existing + response.body.contentLength()
				else -> -1L
			}
			var downloaded = existing
			response.body.byteStream().use { input ->
				FileOutputStream(destination, append).use { output ->
					val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
					while (true) {
						val read = input.read(buffer)
						if (read < 0) break
						output.write(buffer, 0, read)
						downloaded += read
						if (total > 0L) {
							downloadProgress.value = (downloaded.toFloat() / total).coerceIn(0f, 1f)
						}
					}
				}
			}
			if (version.apkSize > 0L && destination.length() != version.apkSize) {
				throw IOException(
					"Download incomplete (${destination.length()} of ${version.apkSize} bytes). Tap Update to resume.",
				)
			}
		}
		return destination
	}

	private fun buildInstallIntent(apk: File): Intent {
		val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.files", apk)
		@Suppress("DEPRECATION")
		return Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
			setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
			setDataAndType(uri, "application/vnd.android.package-archive")
			putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
		}
	}
}
