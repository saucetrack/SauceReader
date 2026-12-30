package org.koitharu.kotatsu.scrobbling.sync

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.trySetForeground
import androidx.appcompat.R as appcompatR

/**
 * Runs tracker sync / SauceTracker import in the background (WorkManager foreground work),
 * so leaving Settings — or backgrounding the app — no longer stops it halfway. Progress
 * shows in a notification and in Settings while it is open; a completion notification
 * carries the summary either way.
 */
@HiltWorker
class TrackerSyncImportWorker @AssistedInject constructor(
	@Assisted context: Context,
	@Assisted params: WorkerParameters,
	private val trackerSyncImport: TrackerSyncImport,
	private val workManager: WorkManager,
) : CoroutineWorker(context, params) {

	private val notificationManager by lazy { NotificationManagerCompat.from(applicationContext) }
	private val mode: String get() = inputData.getString(KEY_MODE) ?: MODE_SYNC
	private var lastNotifiedDone = -1

	override suspend fun doWork(): Result {
		trySetForeground()
		return try {
			val summary = when (mode) {
				MODE_IMPORT -> {
					val result = trackerSyncImport.importFromSauceTracker { done, total ->
						onProgress(done, total)
					}
					applicationContext.getString(
						R.string.import_saucetracker_done,
						result.imported, result.needsPick, result.notFound,
						result.alreadyHere, result.remaining,
					)
				}

				else -> {
					val result = trackerSyncImport.syncTrackers { done, total ->
						onProgress(done, total)
					}
					if (result.total == 0) {
						applicationContext.getString(R.string.sync_trackers_none)
					} else {
						applicationContext.getString(
							R.string.sync_trackers_done,
							result.refreshed, result.updated, result.failed,
						)
					}
				}
			}
			notifyDone(summary)
			Result.success(workDataOf(KEY_SUMMARY to summary))
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			e.printStackTraceDebug()
			val message = e.getDisplayMessage(applicationContext.resources)
			notifyDone(message)
			Result.failure(workDataOf(KEY_SUMMARY to message))
		} finally {
			notificationManager.cancel(FOREGROUND_ID)
		}
	}

	private fun onProgress(done: Int, total: Int) {
		// Settings reads progress from WorkInfo; the notification only needs coarse updates.
		setProgressAsync(workDataOf(KEY_DONE to done, KEY_TOTAL to total, KEY_MODE to mode))
		if (done == lastNotifiedDone || (total > 0 && done < total && done - lastNotifiedDone < 5)) {
			return
		}
		lastNotifiedDone = done
		if (applicationContext.checkNotificationPermission(CHANNEL_ID)) {
			notificationManager.notify(FOREGROUND_ID, buildProgressNotification(done, total))
		}
	}

	override suspend fun getForegroundInfo(): ForegroundInfo {
		val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
			.setName(applicationContext.getString(R.string.services))
			.setShowBadge(false)
			.setVibrationEnabled(false)
			.setSound(null, null)
			.setLightsEnabled(false)
			.build()
		notificationManager.createNotificationChannel(channel)
		val notification = buildProgressNotification(0, 0)
		return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
			ForegroundInfo(FOREGROUND_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
		} else {
			ForegroundInfo(FOREGROUND_ID, notification)
		}
	}

	private fun titleRes(): Int =
		if (mode == MODE_IMPORT) R.string.import_saucetracker else R.string.sync_trackers_now

	private fun buildProgressNotification(done: Int, total: Int) =
		NotificationCompat.Builder(applicationContext, CHANNEL_ID)
			.setContentTitle(applicationContext.getString(titleRes()))
			.setContentText(
				if (total > 0) {
					applicationContext.getString(
						if (mode == MODE_IMPORT) {
							R.string.import_saucetracker_running
						} else {
							R.string.sync_trackers_running
						},
						done, total,
					)
				} else {
					null
				},
			)
			.setPriority(NotificationCompat.PRIORITY_MIN)
			.setCategory(NotificationCompat.CATEGORY_PROGRESS)
			.setSilent(true)
			.setOngoing(true)
			.setOnlyAlertOnce(true)
			.setSmallIcon(R.drawable.general_notification)
			.setContentIntent(screenIntent())
			.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
			.addAction(
				appcompatR.drawable.abc_ic_clear_material,
				applicationContext.getString(android.R.string.cancel),
				workManager.createCancelPendingIntent(id),
			)
			.setProgress(total, done, total == 0)
			.build()

	private fun notifyDone(summary: String) {
		if (!applicationContext.checkNotificationPermission(CHANNEL_ID)) return
		val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
			.setContentTitle(applicationContext.getString(titleRes()))
			.setContentText(summary)
			.setStyle(NotificationCompat.BigTextStyle().bigText(summary))
			.setSmallIcon(R.drawable.general_notification)
			.setAutoCancel(true)
			.setContentIntent(screenIntent())
			.build()
		notificationManager.notify(DONE_ID, notification)
	}

	private fun screenIntent() = PendingIntentCompat.getActivity(
		applicationContext,
		0,
		AppRouter.servicesSettingsIntent(applicationContext),
		0,
		false,
	)

	companion object {

		const val MODE_SYNC = "sync"
		const val MODE_IMPORT = "import"
		const val KEY_MODE = "mode"
		const val KEY_DONE = "done"
		const val KEY_TOTAL = "total"
		const val KEY_SUMMARY = "summary"

		private const val NAME = "tracker_sync_import"
		private const val CHANNEL_ID = "tracker_sync_import"
		// 51/52 belong to Link your library
		private const val FOREGROUND_ID = 53
		private const val DONE_ID = 54

		/** Starts a run unless one is already going; returns false when already running. */
		fun start(workManager: WorkManager, mode: String) {
			val request = OneTimeWorkRequestBuilder<TrackerSyncImportWorker>()
				.setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
				.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
				.setInputData(workDataOf(KEY_MODE to mode))
				.build()
			workManager.enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request)
		}

		fun observe(workManager: WorkManager): Flow<List<WorkInfo>> =
			workManager.getWorkInfosForUniqueWorkFlow(NAME)
	}
}
