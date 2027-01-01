package org.koitharu.kotatsu.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import org.koitharu.kotatsu.settings.compose.SettingsSwitch
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Shape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import org.koitharu.kotatsu.core.ui.util.showSnackbarSafely
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.dialog.showConfirmDialog
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.scrobbling.autotrack.AutoTrackEnqueuer
import org.koitharu.kotatsu.scrobbling.autotrack.AutoTrackNeedsPickFragment
import org.koitharu.kotatsu.scrobbling.autotrack.AutoTrackStore
import org.koitharu.kotatsu.scrobbling.bulk.BulkTrackFragment
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.TrackerTitleLanguage
import org.koitharu.kotatsu.scrobbling.common.ui.ScrobblerAuthHelper
import org.koitharu.kotatsu.scrobbling.discord.data.DiscordAppClient
import androidx.work.WorkInfo
import androidx.work.WorkManager
import org.koitharu.kotatsu.scrobbling.sync.TrackerSyncImportWorker
import org.koitharu.kotatsu.reader.ui.eyeReminderDuration
import org.koitharu.kotatsu.settings.compose.ActionSettingsItem
import org.koitharu.kotatsu.settings.compose.ChoiceDialog
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.DropSauceTheme
import org.koitharu.kotatsu.settings.compose.ListSettingsItem
import org.koitharu.kotatsu.settings.compose.NavigationSettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsGroup
import org.koitharu.kotatsu.settings.compose.SettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsScaffold
import org.koitharu.kotatsu.settings.compose.SwitchSettingsItem
import org.koitharu.kotatsu.settings.compose.rememberBooleanPref
import org.koitharu.kotatsu.settings.compose.rememberIntPref
import org.koitharu.kotatsu.settings.compose.rememberStringPref
import javax.inject.Inject

@AndroidEntryPoint
class ServicesSettingsFragment : BaseComposeSettingsFragment(R.string.services) {

	@Inject
	lateinit var scrobblerAuthHelper: ScrobblerAuthHelper

	@Inject
	lateinit var discordAppClient: DiscordAppClient

	@Inject
	lateinit var autoTrackStore: AutoTrackStore

	@Inject
	lateinit var autoTrackEnqueuer: AutoTrackEnqueuer

	@Inject
	lateinit var workManager: WorkManager

	/** Progress line for the sync/import rows; null shows their normal summaries. */
	private val trackerSyncStatus = MutableStateFlow<String?>(null)
	private val trackerSyncBusy = MutableStateFlow(false)

	/** What an install or update of the Discord app would fix. */
	private val discordStoreProblem = MutableStateFlow<Int?>(null)

	private val scrobblerSummary = MutableStateFlow<Map<ScrobblerService, String?>>(emptyMap())
	private val connectedServices = MutableStateFlow<Set<ScrobblerService>>(emptySet())

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View = ComposeView(requireContext()).apply {
		setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		setContent {
			DropSauceTheme {
				val summaries by scrobblerSummary.asStateFlow().collectAsState()
				val connected by connectedServices.asStateFlow().collectAsState()
				val autoTrackState by autoTrackStore.state.collectAsState()
				val syncStatus by trackerSyncStatus.asStateFlow().collectAsState()
				val syncBusy by trackerSyncBusy.asStateFlow().collectAsState()
				ServicesScreen(
					scrobblerSummaries = summaries,
					connectedServices = connected,
					needsPickCount = autoTrackState.needsPick.distinctBy { it.mangaId }.size,
					onQueueExisting = ::queueExistingFavourites,
					syncStatus = syncStatus,
					syncBusy = syncBusy,
					onSyncTrackers = ::syncTrackersNow,
					onImportSauceTracker = ::confirmImportSauceTracker,
					onOpenNeedsPick = {
						(activity as? SettingsActivity)?.openFragment(
							AutoTrackNeedsPickFragment::class.java,
							null,
							isFromRoot = false,
						)
					},
					onOpenBulkTrack = {
						(activity as? SettingsActivity)?.openFragment(
							BulkTrackFragment::class.java,
							null,
							isFromRoot = false,
						)
					},
					onOpenSuggestions = {
						(activity as? SettingsActivity)?.openFragment(
							SuggestionsSettingsFragment::class.java,
							null,
							isFromRoot = false,
						)
					},
					onOpenStatistics = router::openStatistic,
					onScrobblerClick = ::handleScrobblerClick,
					discordSettings = {
						val storeProblem by discordStoreProblem.collectAsState()
						val isFailing by discordAppClient.isFailing.collectAsState()
						DiscordSettings(
							appProblem = storeProblem ?: R.string.discord_app_unavailable.takeIf { isFailing },
							onOpenStore = { router.openExternalBrowser(getString(R.string.url_discord_store)); Unit }
								.takeIf { storeProblem != null },
						)
					},
				)
			}
		}
	}

	private var observingSyncWork = false
	private var lastSyncWorkId: String? = null

	override fun onResume() {
		super.onResume()
		observeSyncWork()
		lifecycleScope.launch { autoTrackEnqueuer.resume() }
		refreshScrobblers()
		discordStoreProblem.value = when {
			discordAppClient.isAvailable -> null
			discordAppClient.isInstalled -> R.string.discord_app_outdated
			else -> R.string.discord_app_missing
		}
	}

	private fun refreshScrobblers() {
		connectedServices.value = ScrobblerService.entries
			.filter { scrobblerAuthHelper.isAuthorized(it) }
			.toSet()
		ScrobblerService.values().forEach { svc -> refreshScrobblerSummary(svc) }
	}

	private fun refreshScrobblerSummary(service: ScrobblerService) {
		val current = scrobblerSummary.value.toMutableMap()
		if (!scrobblerAuthHelper.isAuthorized(service)) {
			current[service] = getString(R.string.disabled)
			scrobblerSummary.value = current
			return
		}
		val cached = scrobblerAuthHelper.getCachedUser(service)?.nickname
		if (cached != null) {
			current[service] = getString(R.string.logged_in_as, cached)
			scrobblerSummary.value = current
			return
		}
		current[service] = getString(R.string.loading_)
		scrobblerSummary.value = current
		lifecycleScope.launch {
			val text = withContext(Dispatchers.Default) {
				runCatching {
					val user = scrobblerAuthHelper.getUser(service)
					getString(R.string.logged_in_as, user.nickname)
				}.getOrElse {
					it.printStackTraceDebug()
					it.getDisplayMessage(resources)
				}
			}
			scrobblerSummary.value = scrobblerSummary.value + (service to text)
		}
	}

	/** "Also track existing favourites?" Yes, or the manual action (service = null: all opted-in). */
	private fun queueExistingFavourites(service: ScrobblerService?) {
		lifecycleScope.launch {
			val queued = autoTrackEnqueuer.enqueueExistingFavourites(
				services = service?.let { listOf(it) },
			)
			// The queueing outlives the screen if the user navigates back or the
			// display turns off; a detached anchor must not crash the app.
			if (!isAdded) return@launch
			showSnackbarSafely(
				if (queued > 0) {
					getString(R.string.auto_track_queued, queued)
				} else {
					getString(R.string.auto_track_queued_none)
				},
			)
		}
	}

	private fun syncTrackersNow() {
		if (trackerSyncBusy.value) return
		// Background work: leaving Settings or the app no longer stops the run.
		TrackerSyncImportWorker.start(workManager, TrackerSyncImportWorker.MODE_SYNC)
	}

	/** Reflects the background sync/import run in the rows while Settings is open. */
	private fun observeSyncWork() {
		if (observingSyncWork) return
		observingSyncWork = true
		lifecycleScope.launch {
			TrackerSyncImportWorker.observe(workManager).collect { infos ->
				val info = infos.lastOrNull()
				if (info == null) {
					trackerSyncBusy.value = false
					trackerSyncStatus.value = null
					return@collect
				}
				when (info.state) {
					WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
						trackerSyncBusy.value = true
						trackerSyncStatus.value = getString(R.string.sync_trackers_waiting)
					}

					WorkInfo.State.RUNNING -> {
						trackerSyncBusy.value = true
						val done = info.progress.getInt(TrackerSyncImportWorker.KEY_DONE, 0)
						val total = info.progress.getInt(TrackerSyncImportWorker.KEY_TOTAL, 0)
						val isImport = info.progress.getString(TrackerSyncImportWorker.KEY_MODE) ==
							TrackerSyncImportWorker.MODE_IMPORT
						trackerSyncStatus.value = if (total > 0) {
							getString(
								if (isImport) R.string.import_saucetracker_running
								else R.string.sync_trackers_running,
								done, total,
							)
						} else {
							getString(R.string.sync_trackers_waiting)
						}
					}

					else -> {
						val wasBusy = trackerSyncBusy.value
						trackerSyncBusy.value = false
						trackerSyncStatus.value = null
						// Completion summary once, if the run finished while watching.
						if (wasBusy && lastSyncWorkId != info.id.toString() && isAdded) {
							lastSyncWorkId = info.id.toString()
							info.outputData.getString(TrackerSyncImportWorker.KEY_SUMMARY)
								?.let { showSnackbarSafely(it) }
						}
					}
				}
			}
		}
	}

	private fun confirmImportSauceTracker() {
		if (trackerSyncBusy.value) return
		if (!scrobblerAuthHelper.isAuthorized(ScrobblerService.SAUCETRACK)) {
			showSnackbarSafely(getString(R.string.import_saucetracker_sign_in))
			return
		}
		val context = context ?: return
		showConfirmDialog(
			context = context,
			icon = R.drawable.ic_sync_alt,
			title = context.getString(R.string.import_saucetracker),
			message = context.getString(R.string.import_saucetracker_confirm),
			confirmLabel = context.getString(R.string.import_saucetracker),
		) {
			importSauceTracker()
		}
	}

	private fun importSauceTracker() {
		if (trackerSyncBusy.value) return
		TrackerSyncImportWorker.start(workManager, TrackerSyncImportWorker.MODE_IMPORT)
	}

	private fun handleScrobblerClick(service: ScrobblerService) {
		if (!scrobblerAuthHelper.isAuthorized(service)) {
			confirmScrobblerAuth(service)
		} else {
			router.openScrobblerSettings(service)
		}
	}

	private fun confirmScrobblerAuth(service: ScrobblerService) {
		val context = context ?: return
		showConfirmDialog(
			context = context,
			// The popup tints its icon, which would flatten a bitmap logo into a blob.
			icon = if (service.isBitmapIcon) R.drawable.ic_sync else service.iconResId,
			title = context.getString(service.titleResId),
			message = context.getString(R.string.scrobbler_auth_intro, context.getString(service.titleResId)),
			confirmLabel = context.getString(R.string.sign_in),
		) {
			scrobblerAuthHelper.startAuth(context, service).onFailure {
				showSnackbarSafely(it.getDisplayMessage(resources))
			}
		}
	}
}

@Composable
private fun ServicesScreen(
	scrobblerSummaries: Map<ScrobblerService, String?>,
	connectedServices: Set<ScrobblerService>,
	needsPickCount: Int,
	onQueueExisting: (ScrobblerService?) -> Unit,
	syncStatus: String?,
	syncBusy: Boolean,
	onSyncTrackers: () -> Unit,
	onImportSauceTracker: () -> Unit,
	onOpenNeedsPick: () -> Unit,
	onOpenBulkTrack: () -> Unit,
	onOpenSuggestions: () -> Unit,
	onOpenStatistics: () -> Unit,
	onScrobblerClick: (ScrobblerService) -> Unit,
	discordSettings: @Composable () -> Unit,
) {
	var suggestionsEnabled by rememberBooleanPref(AppSettings.KEY_SUGGESTIONS, false)
	var relatedManga by rememberBooleanPref(AppSettings.KEY_RELATED_MANGA, true)
	var statsEnabled by rememberBooleanPref(AppSettings.KEY_STATS_ENABLED, true)
	var readingTime by rememberBooleanPref(AppSettings.KEY_READING_TIME, true)
	var syncTrackingProgress by rememberBooleanPref(AppSettings.KEY_SCROBBLING_PROGRESS_SYNC, true)
	var trackerTitleLanguage by rememberStringPref(
		AppSettings.KEY_TRACKER_TITLE_LANGUAGE,
		TrackerTitleLanguage.ENGLISH.name,
	)

	var eyeReminder by rememberBooleanPref(AppSettings.KEY_EYE_REMINDER, false)
	var eyeReminderInterval by rememberIntPref(
		AppSettings.KEY_EYE_REMINDER_INTERVAL,
		AppSettings.EYE_REMINDER_DEFAULT_INTERVAL,
	)
	var showIntervalDialog by remember { mutableStateOf(false) }
	val resources = LocalContext.current.resources

	val enabledLabel = stringResource(R.string.enabled)
	val disabledLabel = stringResource(R.string.disabled)

	if (showIntervalDialog) {
		val intervals = listOf(15 * 60, 20 * 60, 30 * 60, 45 * 60, 60 * 60)
		ChoiceDialog(
			title = stringResource(R.string.eye_reminder_interval),
			entries = intervals.map { eyeReminderDuration(resources, it) },
			selectedIndex = intervals.indexOf(eyeReminderInterval),
			onSelect = {
				eyeReminderInterval = intervals[it]
				eyeReminder = true
			},
			onDismiss = { showIntervalDialog = false },
			icon = R.drawable.ic_eye_tracking,
		)
	}

	SettingsScaffold {
		item {
			SettingsGroup(title = "General") {
				item { pos ->
					NavigationSettingsItem(
						title = stringResource(R.string.suggestions),
						subtitle = if (suggestionsEnabled) enabledLabel else disabledLabel,
						icon = R.drawable.ic_suggestion,
						
						shape = pos.shape,
						onClick = onOpenSuggestions,
					)
				}
				item { pos ->
					SwitchSettingsItem(
						title = stringResource(R.string.related_manga),
						subtitle = stringResource(R.string.related_manga_summary),
						checked = relatedManga,
						onCheckedChange = { relatedManga = it },
						icon = R.drawable.ic_heart_outline,
						
						shape = pos.shape,
					)
				}
				item { pos ->
					// Combined row: tapping the row opens the statistics page, the trailing
					// switch (split off by a divider) toggles collection on/off.
					SettingsItem(
						title = stringResource(R.string.reading_stats),
						subtitle = if (statsEnabled) enabledLabel else disabledLabel,
						icon = R.drawable.ic_timelapse,
						shape = pos.shape,
						onClick = onOpenStatistics,
						trailing = {
							Row(verticalAlignment = Alignment.CenterVertically) {
								VerticalDivider(modifier = Modifier.height(32.dp))
								Spacer(Modifier.width(14.dp))
								SettingsSwitch(
									checked = statsEnabled,
									onCheckedChange = { statsEnabled = it },
								)
							}
						},
					)
				}
				item { pos ->
					SwitchSettingsItem(
						title = stringResource(R.string.reading_time_estimation),
						subtitle = stringResource(R.string.reading_time_estimation_summary),
						checked = readingTime,
						onCheckedChange = { readingTime = it },
						icon = R.drawable.ic_timer,

						shape = pos.shape,
					)
				}
				item { pos ->
					// Same split row as reading stats: the row picks the interval, the switch toggles.
					SettingsItem(
						title = stringResource(R.string.eye_reminder),
						subtitle = if (eyeReminder) {
							stringResource(R.string.eye_reminder_summary, eyeReminderDuration(resources, eyeReminderInterval))
						} else {
							disabledLabel
						},
						icon = R.drawable.ic_eye_tracking,
						shape = pos.shape,
						onClick = { showIntervalDialog = true },
						trailing = {
							Row(verticalAlignment = Alignment.CenterVertically) {
								VerticalDivider(modifier = Modifier.height(32.dp))
								Spacer(Modifier.width(14.dp))
								SettingsSwitch(
									checked = eyeReminder,
									onCheckedChange = { eyeReminder = it },
								)
							}
						},
					)
				}
			}
		}
		item { Spacer(Modifier.height(8.dp).fillMaxWidth()) }
		item {
			Column {
				SettingsGroup(title = stringResource(R.string.tracking)) {
					item { pos ->
						SwitchSettingsItem(
							title = stringResource(R.string.sync_progress_from_tracking),
							subtitle = stringResource(R.string.sync_progress_from_tracking_summary),
							checked = syncTrackingProgress,
							onCheckedChange = { syncTrackingProgress = it },
							icon = R.drawable.ic_sync_alt,
							main = true,
						)
					}
				}
				Spacer(Modifier.height(8.dp).fillMaxWidth())
				SettingsGroup {
					item { pos ->
						ActionSettingsItem(
							title = stringResource(R.string.sync_trackers_now),
							subtitle = syncStatus
								?: stringResource(R.string.sync_trackers_now_summary),
							icon = R.drawable.ic_sync_alt,
							shape = pos.shape,
							enabled = !syncBusy,
							onClick = onSyncTrackers,
						)
					}
					item { pos ->
						ActionSettingsItem(
							title = stringResource(R.string.import_saucetracker),
							subtitle = if (ScrobblerService.SAUCETRACK in connectedServices) {
								stringResource(R.string.import_saucetracker_summary)
							} else {
								stringResource(R.string.import_saucetracker_sign_in)
							},
							icon = R.drawable.ic_bulk_track,
							shape = pos.shape,
							enabled = !syncBusy,
							onClick = onImportSauceTracker,
						)
					}
				}
				Spacer(Modifier.height(8.dp).fillMaxWidth())
				SettingsGroup {
					item { pos ->
						NavigationSettingsItem(
							title = stringResource(R.string.bulk_track),
							subtitle = stringResource(R.string.bulk_track_summary),
							icon = R.drawable.ic_bulk_track,
							shape = pos.shape,
							onClick = onOpenBulkTrack,
						)
					}
					item { pos ->
						val languages = TrackerTitleLanguage.entries
						ListSettingsItem(
							title = stringResource(R.string.tracker_title_language),
							entries = languages.map { stringResource(it.titleResId) },
							entryValues = languages.map { it.name },
							selectedValue = trackerTitleLanguage,
							onValueChange = { trackerTitleLanguage = it },
							icon = R.drawable.ic_tracker_language,
							shape = pos.shape,
						)
					}
				}
				Spacer(Modifier.height(8.dp).fillMaxWidth())
				// Canonical icon/title/tint metadata lives on ScrobblerService; do not duplicate
				// drawable choices here, or bitmap logos can drift and get tinted into silhouettes.
				val services = listOf(
					ScrobblerService.SAUCETRACK,
					ScrobblerService.MANGAUPDATES,
					ScrobblerService.MAL,
					ScrobblerService.COMICK,
				)
				SettingsGroup(title = stringResource(R.string.auto_track_on_favourite)) {
					services.forEach { svc ->
						item { pos ->
							AutoTrackSwitch(
								service = svc,
								connected = svc in connectedServices,
								shape = pos.shape,
								onQueueExisting = { onQueueExisting(svc) },
							)
						}
					}
					item { pos ->
						NavigationSettingsItem(
							title = stringResource(R.string.auto_track_needs_pick),
							subtitle = stringResource(
								R.string.auto_track_needs_pick_summary,
								needsPickCount,
							),
							icon = R.drawable.ic_bulk_track,
							shape = pos.shape,
							onClick = onOpenNeedsPick,
						)
					}
					item { pos ->
						ActionSettingsItem(
							title = stringResource(R.string.auto_track_existing_now),
							subtitle = stringResource(R.string.auto_track_existing_now_summary),
							icon = R.drawable.ic_sync_alt,
							shape = pos.shape,
							onClick = { onQueueExisting(null) },
						)
					}
				}
				Spacer(Modifier.height(8.dp).fillMaxWidth())
				SettingsGroup {
					services.forEach { svc ->
						item { pos ->
							ActionSettingsItem(
								title = stringResource(svc.titleResId),
								subtitle = scrobblerSummaries[svc],
								icon = svc.iconResId,
								tintIcon = !svc.isBitmapIcon,
								shape = pos.shape,
								onClick = { onScrobblerClick(svc) },
							)
						}
					}
				}
			}
		}
		item { Spacer(Modifier.height(8.dp).fillMaxWidth()) }
		item { discordSettings() }
		item { Spacer(Modifier.height(24.dp).fillMaxWidth()) }
	}
}

@Composable
private fun DiscordSettings(
	@StringRes appProblem: Int?,
	onOpenStore: (() -> Unit)?,
) {
	var rpcEnabled by rememberBooleanPref(AppSettings.KEY_DISCORD_RPC, false)
	var skipNsfw by rememberBooleanPref(AppSettings.KEY_DISCORD_RPC_SKIP_NSFW, false)

	Column {
		SettingsGroup(title = stringResource(R.string.discord)) {
			item {
				SwitchSettingsItem(
					title = stringResource(R.string.discord_rpc),
					subtitle = stringResource(R.string.discord_rpc_summary),
					checked = rpcEnabled,
					onCheckedChange = { rpcEnabled = it },
					icon = R.drawable.ic_discord,
					main = true,
				)
			}
		}
		Spacer(Modifier.height(8.dp).fillMaxWidth())
		SettingsGroup {
			item { pos ->
				SettingsItem(
					title = stringResource(R.string.discord_connection),
					subtitle = stringResource(
						if (rpcEnabled) appProblem ?: R.string.discord_app_active else R.string.disabled,
					),
					icon = R.drawable.ic_cable,
					shape = pos.shape,
					enabled = rpcEnabled,
					onClick = onOpenStore,
				)
			}
			item { pos ->
				SwitchSettingsItem(
					title = stringResource(R.string.disable_nsfw),
					subtitle = stringResource(R.string.rpc_skip_nsfw_summary),
					checked = skipNsfw,
					onCheckedChange = { skipNsfw = it },
					icon = R.drawable.ic_nsfw,
					shape = pos.shape,
					enabled = rpcEnabled,
				)
			}
		}
	}
}

/** One opt-in switch per tracker; only connected trackers can be enabled. Off by default. */
@Composable
private fun AutoTrackSwitch(
	service: ScrobblerService,
	connected: Boolean,
	shape: Shape,
	onQueueExisting: () -> Unit,
) {
	var enabled by rememberBooleanPref(AppSettings.autoTrackOnFavouriteKey(service), false)
	var showExistingPrompt by remember { mutableStateOf(false) }
	if (showExistingPrompt) {
		androidx.compose.material3.AlertDialog(
			onDismissRequest = { showExistingPrompt = false },
			title = { androidx.compose.material3.Text(stringResource(R.string.auto_track_existing_prompt_title)) },
			text = {
				androidx.compose.material3.Text(
					stringResource(
						R.string.auto_track_existing_prompt_message,
						stringResource(service.titleResId),
					),
				)
			},
			confirmButton = {
				androidx.compose.material3.TextButton(
					onClick = {
						showExistingPrompt = false
						enabled = true
						onQueueExisting()
					},
				) {
					androidx.compose.material3.Text(stringResource(R.string.auto_track_existing_yes))
				}
			},
			dismissButton = {
				androidx.compose.material3.TextButton(
					onClick = {
						showExistingPrompt = false
						enabled = true
					},
				) {
					androidx.compose.material3.Text(stringResource(R.string.auto_track_existing_no))
				}
			},
		)
	}
	SwitchSettingsItem(
		title = stringResource(service.titleResId),
		subtitle = if (connected) {
			stringResource(R.string.auto_track_on_favourite_summary)
		} else {
			stringResource(R.string.auto_track_sign_in_first)
		},
		checked = enabled && connected,
		onCheckedChange = { checked ->
			if (checked) {
				// Enabling asks about the existing library first; either answer enables.
				showExistingPrompt = true
			} else {
				enabled = false
			}
		},
		icon = service.iconResId,
		// SauceTracker's full-colour bitmap must not be tinted (grey-square bug in 0.1.8).
		tintIcon = !service.isBitmapIcon,
		shape = shape,
		enabled = connected,
	)
}
