package org.koitharu.kotatsu.settings.about

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePaddingRelative
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.util.showSnackbarSafely
import org.koitharu.kotatsu.core.util.FileSize
import org.koitharu.kotatsu.core.util.ext.end
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.start
import org.koitharu.kotatsu.databinding.ActivityStatsBinding
import org.koitharu.kotatsu.settings.about.changelog.toReleaseNotes
import org.koitharu.kotatsu.settings.compose.DropSauceTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@AndroidEntryPoint
class AppUpdateActivity : BaseActivity<ActivityStatsBinding>() {

	private val viewModel: AppUpdateViewModel by viewModels()
	private var isAutoDownloadStarted = false

	private val bottomInset = mutableIntStateOf(0)
	private val errorText = mutableStateOf<String?>(null)
	private lateinit var dockComposeView: ComposeView


	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityStatsBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.update_available)
		viewModel.onError.observeEvent(this) { e ->
			errorText.value = e.getDisplayMessage(resources)
		}
		viewModel.onDownloadDone.observeEvent(this) { intent ->
			try {
				startActivity(intent)
			} catch (e: ActivityNotFoundException) {
				e.printStackTraceDebug()
			}
		}

		viewBinding.composeView.setViewCompositionStrategy(
			ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed,
		)
		viewBinding.composeView.setContent {
			DropSauceTheme {
				val version by viewModel.nextVersion.collectAsState()
				val fetchError by viewModel.fetchError.collectAsState()
				val isDownloading by viewModel.isDownloading.collectAsState()

				LaunchedEffect(version) {
					if (version != null &&
						intent?.getBooleanExtra(AppRouter.KEY_AUTO_DOWNLOAD, false) == true &&
						!isAutoDownloadStarted
					) {
						isAutoDownloadStarted = true
						doUpdate()
					}
				}

				val release = remember(version) {
					version?.let { v ->
						val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
							.withZone(ZoneId.systemDefault())
						val date = runCatching { formatter.format(Instant.parse(v.publishedAt)) }.getOrDefault("")
						v.toReleaseNotes(date)
					}
				}
				val apkSizeText = remember(version) {
					version?.takeIf { it.apkSize > 0L }?.let { FileSize.BYTES.format(this, it.apkSize) }.orEmpty()
				}

				AppUpdateContent(
					release = release,
					currentVersion = BuildConfig.VERSION_NAME,
					apkSizeText = apkSizeText,
					isDownloading = isDownloading,
					fetchError = fetchError,
					bottomInset = with(LocalDensity.current) { bottomInset.intValue.toDp() },
					onRetryFetch = viewModel::fetchUpdate,
				)
			}
		}

		// Anchored directly to the CoordinatorLayout so it stays pinned above the navigation bar
		// while the collapsing app bar scrolls the changelog content above it.
		dockComposeView = ComposeView(this).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				DropSauceTheme {
					val version by viewModel.nextVersion.collectAsState()
					val isDownloading by viewModel.isDownloading.collectAsState()
					val downloadProgress by viewModel.downloadProgress.collectAsState()
					val downloadError by viewModel.downloadError.collectAsState()
					val installIntent by viewModel.installIntent.collectAsState()
					if (version != null) {
						UpdateActionDock(
							isDownloading = isDownloading,
							downloadProgress = downloadProgress,
							isReadyToInstall = installIntent != null,
							errorMessage = downloadError ?: errorText.value,
							bottomInset = with(LocalDensity.current) { bottomInset.intValue.toDp() },
							onUpdateClick = ::doUpdate,
							onCancelDownload = {
								errorText.value = null
								viewModel.cancelDownload()
							},
							onOpenGitHub = ::openInBrowser,
						)
					}
				}
			}
		}
		viewBinding.root.addView(
			dockComposeView,
			CoordinatorLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT,
			).apply {
				gravity = Gravity.BOTTOM
			},
		)
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePaddingRelative(
			start = bars.start(v),
			top = bars.top,
			end = bars.end(v),
		)
		viewBinding.composeView.updatePaddingRelative(start = bars.start(v), end = bars.end(v))
		dockComposeView.updatePaddingRelative(start = bars.start(v), end = bars.end(v))
		bottomInset.intValue = bars.bottom
		return insets
	}

	private fun doUpdate() {
		errorText.value = null
		viewModel.installIntent.value?.let { intent ->
			try {
				startActivity(intent)
			} catch (e: Exception) {
				errorText.value = e.getDisplayMessage(resources)
			}
			return
		}
		viewModel.startDownload()
	}

	private fun openInBrowser() {
		val latestVersion = viewModel.nextVersion.value ?: return
		if (!router.openExternalBrowser(latestVersion.url, getString(R.string.open_in_browser))) {
			viewBinding.composeView.showSnackbarSafely(getString(R.string.operation_not_supported), Snackbar.LENGTH_SHORT)
		}
	}

}
