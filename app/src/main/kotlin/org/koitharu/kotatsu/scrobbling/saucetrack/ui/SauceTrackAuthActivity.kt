package org.koitharu.kotatsu.scrobbling.saucetrack.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.net.toUri
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.listInsets
import org.koitharu.kotatsu.databinding.ActivitySaucetrackAuthBinding
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.ui.config.ScrobblerConfigActivity
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceTrackRepository
import javax.inject.Inject

// Preview connects as its own app variant so its key (SauceReader Preview) never
// revokes the main app's SauceReader key, and vice versa.
private val CONNECT_URL: String
	get() = if (org.koitharu.kotatsu.BuildConfig.BUILD_TYPE == "preview") {
		// Device label distinguishes this key server-side: reconnecting Preview
		// revokes only the previous Preview key on this device.
		"https://saucetracker.vercel.app/connect?app=saucereader-preview&device=" +
			android.net.Uri.encode(android.os.Build.MODEL.orEmpty().take(40))
	} else {
		"https://saucetracker.vercel.app/connect?app=saucereader"
	}

/**
 * SauceTracker sign-in: one-tap connect only. The site hands back a single-use code through
 * saucereader://auth, exchanged immediately for a full-scope API key. There is no API-key paste
 * option. Codes and keys are never logged.
 */
@AndroidEntryPoint
class SauceTrackAuthActivity : BaseActivity<ActivitySaucetrackAuthBinding>(), View.OnClickListener {

	@Inject
	lateinit var repository: SauceTrackRepository

	private var exchanging = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivitySaucetrackAuthBinding.inflate(layoutInflater))
		viewBinding.buttonCancel.setOnClickListener(this)
		viewBinding.buttonConnect.setOnClickListener(this)
		handleDeepLink(intent)
	}

	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		setIntent(intent)
		handleDeepLink(intent)
	}

	private fun handleDeepLink(intent: Intent?) {
		val data = intent?.data ?: return
		if ((data.scheme != "saucereader" && data.scheme != "saucereader-preview") || data.host != "auth") return
		when {
			data.getQueryParameter("error") == "cancelled" -> {
				Toast.makeText(this, R.string.saucetracker_connect_cancelled, Toast.LENGTH_SHORT).show()
			}

			else -> data.getQueryParameter("code")?.takeIf { it.isNotBlank() }?.let(::exchangeCode)
		}
	}

	private fun exchangeCode(code: String) {
		if (exchanging) return
		exchanging = true
		viewBinding.buttonConnect.isEnabled = false
		viewBinding.buttonConnect.text = getString(R.string.saucetracker_connecting)
		lifecycleScope.launch {
			runCatching { repository.exchangeConnectCode(code) }
				.onSuccess { displayName ->
					Toast.makeText(
						this@SauceTrackAuthActivity,
						getString(R.string.saucetracker_connected_as, displayName),
						Toast.LENGTH_LONG,
					).show()
					startActivity(
						Intent(this@SauceTrackAuthActivity, ScrobblerConfigActivity::class.java)
							.putExtra(AppRouter.KEY_ID, ScrobblerService.SAUCETRACK.id),
					)
					finishAfterTransition()
				}
				.onFailure { error ->
					exchanging = false
					viewBinding.buttonConnect.isEnabled = true
					viewBinding.buttonConnect.text = getString(R.string.connect_saucetracker)
					Toast.makeText(
						this@SauceTrackAuthActivity,
						error.message ?: getString(R.string.saucetracker_connect_failed),
						Toast.LENGTH_LONG,
					).show()
				}
		}
	}

	override fun onApplyWindowInsets(
		v: View,
		insets: WindowInsetsCompat
	): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or
			WindowInsetsCompat.Type.displayCutout()
		val safe = insets.getInsets(typeMask).listInsets(resources)
		v.updatePadding(safe.left, safe.top, safe.right, safe.bottom)
		return insets.consume(v, typeMask)
	}

	override fun onClick(v: View) {
		when (v.id) {
			R.id.button_cancel -> finish()
			R.id.button_connect -> openConnect()
		}
	}

	@SuppressLint("UnsafeImplicitIntentLaunch")
	private fun openConnect() {
		runCatching {
			startActivity(Intent(Intent.ACTION_VIEW, CONNECT_URL.toUri()))
		}.onFailure {
			Toast.makeText(this, R.string.saucetracker_connect_failed, Toast.LENGTH_LONG).show()
		}
	}

}
