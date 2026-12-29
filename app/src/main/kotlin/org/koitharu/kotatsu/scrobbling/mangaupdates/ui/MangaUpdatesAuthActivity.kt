package org.koitharu.kotatsu.scrobbling.mangaupdates.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.core.net.toUri
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.util.DefaultTextWatcher
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.listInsets
import org.koitharu.kotatsu.databinding.ActivityMangaupdatesAuthBinding
import org.koitharu.kotatsu.parsers.util.urlEncoded

/**
 * MangaUpdates sign-in is username/password (its API has no OAuth), the same shape as Kitsu's
 * screen: credentials are handed to ScrobblerConfigActivity through the
 * saucereader://mangaupdates-auth deep link, which exchanges them for a session token. The password
 * is never stored.
 */
class MangaUpdatesAuthActivity : BaseActivity<ActivityMangaupdatesAuthBinding>(),
	View.OnClickListener,
	DefaultTextWatcher,
	TextView.OnEditorActionListener {

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMangaupdatesAuthBinding.inflate(layoutInflater))
		viewBinding.buttonCancel.setOnClickListener(this)
		viewBinding.buttonDone.setOnClickListener(this)
		viewBinding.editUsername.addTextChangedListener(this)
		viewBinding.editUsername.setOnEditorActionListener(this)
		viewBinding.editPassword.addTextChangedListener(this)
		viewBinding.editPassword.setOnEditorActionListener(this)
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
			R.id.button_done -> continueAuth()
		}
	}

	override fun onEditorAction(
		v: TextView,
		actionId: Int,
		event: KeyEvent?
	): Boolean = when (v.id) {
		R.id.edit_username -> {
			viewBinding.editPassword.requestFocus()
			true
		}

		R.id.edit_password -> {
			if (viewBinding.buttonDone.isEnabled) {
				continueAuth()
				true
			} else {
				false
			}
		}

		else -> false
	}

	override fun afterTextChanged(s: Editable?) {
		val username = viewBinding.editUsername.text?.toString()?.trim()
		val password = viewBinding.editPassword.text?.toString()
		viewBinding.buttonDone.isEnabled = !username.isNullOrEmpty() && !password.isNullOrEmpty()
	}

	@SuppressLint("UnsafeImplicitIntentLaunch")
	private fun continueAuth() {
		val username = viewBinding.editUsername.text?.toString()?.trim().orEmpty()
		val password = viewBinding.editPassword.text?.toString().orEmpty()
		val url = "saucereader://mangaupdates-auth?code=" + "$username;$password".urlEncoded()
		val intent = Intent(Intent.ACTION_VIEW, url.toUri())
		startActivity(intent)
		finishAfterTransition()
	}
}
