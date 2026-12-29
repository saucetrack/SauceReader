package org.koitharu.kotatsu.core.ui.util

import android.view.View
import androidx.fragment.app.Fragment
import com.google.android.material.snackbar.Snackbar

/**
 * Snackbar.make throws IllegalArgumentException ("No suitable parent found") when
 * the anchor view is no longer attached to a window — e.g. async work finishing
 * after the user navigated back or the screen turned off. A confirmation message
 * is never worth a crash: show it only while attached, and swallow the race where
 * the view detaches between the check and the call.
 */
fun View?.showSnackbarSafely(text: CharSequence, duration: Int = Snackbar.LENGTH_LONG) {
	val anchor = this ?: return
	if (!anchor.isAttachedToWindow) return
	runCatching {
		Snackbar.make(anchor, text, duration).show()
	}
}

fun Fragment.showSnackbarSafely(text: CharSequence, duration: Int = Snackbar.LENGTH_LONG) {
	if (!isAdded) return
	view.showSnackbarSafely(text, duration)
}
