package org.koitharu.kotatsu.settings.sources.catalog

import android.annotation.SuppressLint
import android.os.Bundle
import android.content.ActivityNotFoundException
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.dialog.showConfirmDialog
import org.koitharu.kotatsu.core.util.ext.downloadTo
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.extensions.install.ExtensionUpdateWorker
import org.koitharu.kotatsu.extensions.install.SessionInstaller
import org.koitharu.kotatsu.extensions.install.ShizukuExtensionInstaller
import org.koitharu.kotatsu.lnreader.LnPluginManager
import org.koitharu.kotatsu.mihon.MihonExtensionLoader
import java.io.File
import java.io.IOException
import javax.inject.Inject

@AndroidEntryPoint
class SourcesCatalogActivity : CatalogActivity() {

	@Inject
	lateinit var imageLoader: ImageLoader

	@Inject
	lateinit var settings: AppSettings

	@Inject
	lateinit var shizukuInstaller: ShizukuExtensionInstaller

	@Inject
	lateinit var sessionInstaller: SessionInstaller

	@Inject
	lateinit var extensionUpdateScheduler: ExtensionUpdateWorker.Scheduler

	@Inject
	lateinit var storeManager: ExtensionStoreManager

	@Inject
	lateinit var lnPluginManager: LnPluginManager

	@Inject
	@BaseHttpClient
	lateinit var httpClient: OkHttpClient

	private val viewModel by viewModels<SourcesCatalogViewModel>()
	private val isAutoMigrate by lazy(LazyThreadSafetyMode.NONE) {
		intent?.getBooleanExtra(AppRouter.KEY_SOURCE_CATALOG_AUTO_MIGRATE, false) == true
	}
	private lateinit var installer: ExtensionInstallerController

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		installer = ExtensionInstallerController(
			registryOwner = this,
			contextProvider = { this },
			scope = lifecycleScope,
			viewModel = viewModel,
			settings = settings,
			shizukuInstaller = shizukuInstaller,
			sessionInstaller = sessionInstaller,
			extensionUpdateScheduler = extensionUpdateScheduler,
			storeManager = storeManager,
			lnPluginManager = lnPluginManager,
			httpClient = httpClient,
			onCloseForPermission = ::closeExtensionManagerToExplore,
		)
		installer.clearOldApks()
		installer.onExtensionInstalled = { sourceName ->
			val source = MangaSource(sourceName)
			Snackbar.make(viewBinding.composeView, R.string.extension_installed, Snackbar.LENGTH_LONG)
				.setAction(R.string.action_open) { router.openList(source, null, null) }
				.show()
		}
		installer.attach(this)
		val catalogRouter = router
		setCatalogContent { bottomInset ->
			SourcesCatalogScreen(
				viewModel = viewModel,
				imageLoader = imageLoader,
				router = catalogRouter,
				bottomInset = bottomInset,
				onScrollToTop = { appBar.setExpanded(true, isAnimationsEnabled) },
			)
		}
		addMenuProvider(SourcesCatalogMenuProvider(viewBinding.toolbar, viewModel) { router.openExtensionStores() })
		if (!settings.isShizukuInstallerEnabled && !settings.isPrivateInstallEnabled) {
			installer.ensureInstallPermissionAccess()
		}
		if (isAutoMigrate && settings.isPrivateInstallEnabled && savedInstanceState == null) {
			lifecycleScope.launch {
				viewModel.isRefreshing.value = true
				val count = try {
					withContext(Dispatchers.IO) { viewModel.reloadAndCheckMigration() }
				} finally {
					viewModel.isRefreshing.value = false
				}
				if (count <= 0) return@launch
				if (!viewModel.hasExternalRepoConfigured()) {
					Toast.makeText(
						this@SourcesCatalogActivity,
						R.string.private_extensions_no_repo,
						Toast.LENGTH_LONG,
					).show()
					return@launch
				}
				showConfirmDialog(
					context = this@SourcesCatalogActivity,
					icon = R.drawable.ic_migrate,
					title = getString(R.string.private_extensions_migration_title),
					message = getString(R.string.private_extensions_migration_message, count),
				) {
					viewModel.performMigration()
				}
			}
		}
	}

	private fun closeExtensionManagerToExplore() {
		startActivity(
			AppRouter.homeIntent(this)
				.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
		)
		finish()
	}
}
