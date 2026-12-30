package org.koitharu.kotatsu.reader.ui.comments

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.hasGlobalPoint
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug

/**
 * Source comments test feature (ZE, 2026-12-29): a translucent speech-bubble button that only
 * shows with the reader tools and slides in a right-hand panel holding the source site's own
 * chapter page, scrolled to its comment section. Nothing is rendered at the end of a chapter.
 *
 * Kept in this one file on purpose: the whole feature can be ripped out by deleting it plus the
 * few wiring lines in ReaderActivity and the Reading settings rows.
 */
object SourceCommentsPrefs {

	const val KEY_ENABLED = "source_comments_enabled"
	const val KEY_BUBBLE_SIZE_DP = "source_comments_bubble_size_dp"
	const val DEFAULT_BUBBLE_SIZE_DP = 48
	const val MIN_BUBBLE_SIZE_DP = 36
	const val MAX_BUBBLE_SIZE_DP = 64

	fun prefs(context: Context): SharedPreferences =
		PreferenceManager.getDefaultSharedPreferences(context)

	fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

	fun bubbleSizeDp(context: Context): Int =
		prefs(context).getInt(KEY_BUBBLE_SIZE_DP, DEFAULT_BUBBLE_SIZE_DP)
			.coerceIn(MIN_BUBBLE_SIZE_DP, MAX_BUBBLE_SIZE_DP)
}

// SauceReader navy shell; the site's own comment styling stays inside it.
private const val NAVY = 0xFF0B1F3A.toInt()
private const val NAVY_TRANSLUCENT = 0x8C0B1F3A.toInt()
private const val NAVY_PRESSED = 0xD90B1F3A.toInt()

class SourceCommentsPanel(
	private val root: CoordinatorLayout,
	private val onBubbleClick: () -> Unit,
	private val onOpenChanged: (Boolean) -> Unit = {},
) {

	private val context: Context get() = root.context
	private val density: Float get() = context.resources.displayMetrics.density
	private fun dp(value: Int): Int = (value * density).toInt()

	private var toolsVisible = false
	private var topInsetPx = dp(72)
	private var currentUrl: String? = null

	val isOpen: Boolean get() = panel.isVisible

	private val bubble = ImageButton(context).apply {
		setImageResource(R.drawable.ic_speech_bubble)
		imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
		contentDescription = context.getString(R.string.source_comments)
		background = StateListDrawable().apply {
			addState(
				intArrayOf(android.R.attr.state_pressed),
				GradientDrawable().apply {
					shape = GradientDrawable.OVAL
					setColor(NAVY_PRESSED)
				},
			)
			addState(
				intArrayOf(),
				GradientDrawable().apply {
					shape = GradientDrawable.OVAL
					setColor(NAVY_TRANSLUCENT)
				},
			)
		}
		elevation = dp(6).toFloat()
		isVisible = false
		setOnClickListener { onBubbleClick() }
	}

	private val scrim = View(context).apply {
		setBackgroundColor(0x66000000)
		isVisible = false
		setOnClickListener { close() }
	}

	private val titleView = TextView(context).apply {
		text = context.getString(R.string.source_comments)
		setTextColor(Color.WHITE)
		textSize = 17f
		maxLines = 1
		ellipsize = android.text.TextUtils.TruncateAt.END
	}

	private val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
		max = 100
		isVisible = false
	}

	private val errorText = TextView(context).apply {
		text = context.getString(R.string.source_comments_load_failed)
		setTextColor(Color.WHITE)
		gravity = Gravity.CENTER
	}

	private val errorView = LinearLayout(context).apply {
		orientation = LinearLayout.VERTICAL
		gravity = Gravity.CENTER
		setPadding(dp(24), dp(24), dp(24), dp(24))
		isVisible = false
		addView(errorText)
		addView(
			TextView(context).apply {
				text = context.getString(R.string.retry)
				setTextColor(Color.WHITE)
				gravity = Gravity.CENTER
				setPadding(dp(16), dp(12), dp(16), dp(12))
				setOnClickListener {
					(parent as? View)?.isVisible = false
					currentUrl?.let { webView.loadUrl(it) }
				}
			},
		)
		addView(
			TextView(context).apply {
				text = context.getString(R.string.source_comments_open_full_page)
				setTextColor(Color.WHITE)
				gravity = Gravity.CENTER
				setPadding(dp(16), dp(12), dp(16), dp(12))
				setOnClickListener {
					(parent as? View)?.isVisible = false
					currentUrl?.let { url ->
						runCatching {
							context.startActivity(
								android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)),
							)
						}
					}
				}
			},
		)
	}

	private val webView: WebView = WebView(context).apply {
		layoutParams = FrameLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT,
			ViewGroup.LayoutParams.MATCH_PARENT,
		)
		settings.javaScriptEnabled = true
		settings.domStorageEnabled = true
		settings.useWideViewPort = true
		settings.loadWithOverviewMode = true
		settings.setSupportZoom(true)
		settings.builtInZoomControls = true
		settings.displayZoomControls = false
		@Suppress("DEPRECATION")
		settings.databaseEnabled = true
		settings.allowContentAccess = false
		settings.allowFileAccess = false
		CookieManager.getInstance().setAcceptCookie(true)
		CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
		webChromeClient = object : WebChromeClient() {
			override fun onProgressChanged(view: WebView?, newProgress: Int) {
				progressBar.progress = newProgress
				progressBar.isVisible = newProgress in 1..99
			}
		}
		webViewClient = object : WebViewClient() {
			override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
				errorView.isVisible = false
			}

			override fun onPageFinished(view: WebView?, url: String?) {
				progressBar.isVisible = false
				// Comment widgets (Disqus etc.) often lazy-load after the chapter; retry
				// a few times, then say so plainly instead of showing the whole chapter.
				val delays = longArrayOf(0L, 800L, 2000L, 4000L, 7000L)
				delays.forEachIndexed { index, delay ->
					view?.postDelayed({
						if (!panel.isVisible) return@postDelayed
						view.evaluateJavascript(COMMENTS_JS) { result ->
							if (result?.contains("yes") == true) {
								errorView.isVisible = false
							} else if (index == delays.lastIndex) {
								errorText.text =
									context.getString(R.string.source_comments_not_found)
								errorView.isVisible = true
							}
						}
					}, delay)
				}
			}

			override fun onReceivedError(
				view: WebView?,
				request: WebResourceRequest?,
				error: WebResourceError?,
			) {
				if (request?.isForMainFrame == true) {
					progressBar.isVisible = false
					errorView.isVisible = true
				}
			}
		}
	}

	private val panel: LinearLayout = LinearLayout(context).apply {
		orientation = LinearLayout.VERTICAL
		setBackgroundColor(NAVY)
		elevation = dp(16).toFloat()
		isVisible = false
		addView(
			LinearLayout(context).apply {
				orientation = LinearLayout.HORIZONTAL
				gravity = Gravity.CENTER_VERTICAL
				setPadding(dp(16), dp(24), dp(8), dp(8))
				addView(
					titleView,
					LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
				)
				addView(
					ImageButton(context).apply {
						setImageResource(R.drawable.ic_close)
						imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
						background = null
						contentDescription = context.getString(R.string.close)
						setOnClickListener { close() }
					},
					LinearLayout.LayoutParams(dp(48), dp(48)),
				)
			},
			LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT,
			),
		)
		addView(
			progressBar,
			LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)),
		)
		addView(
			FrameLayout(context).apply {
				addView(webView)
				addView(
					errorView,
					FrameLayout.LayoutParams(
						ViewGroup.LayoutParams.MATCH_PARENT,
						ViewGroup.LayoutParams.MATCH_PARENT,
					),
				)
			},
			LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
		)
	}

	init {
		root.addView(
			scrim,
			CoordinatorLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT,
			),
		)
		root.addView(panel, panelLayoutParams())
		root.addView(bubble, bubbleLayoutParams())
		refreshBubble()
	}

	private fun panelLayoutParams(): CoordinatorLayout.LayoutParams {
		val screenWidth = context.resources.displayMetrics.widthPixels
		// Near full-width on a phone, capped on wide screens, like the comix.li slider.
		val width = minOf((screenWidth * 0.92f).toInt(), dp(560))
		return CoordinatorLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT).apply {
			gravity = Gravity.END
		}
	}

	private fun bubbleLayoutParams(): CoordinatorLayout.LayoutParams {
		// Visual size is adjustable; the tap target never drops below 48dp.
		val size = maxOf(dp(SourceCommentsPrefs.bubbleSizeDp(context)), dp(48))
		return CoordinatorLayout.LayoutParams(size, size).apply {
			gravity = Gravity.TOP or Gravity.END
			topMargin = topInsetPx
			marginEnd = dp(12)
		}
	}

	/** Reader tools shown/hidden: the bubble follows them and never floats over clean reading. */
	fun setToolsVisible(visible: Boolean) {
		toolsVisible = visible
		refreshBubble()
	}

	/** Keeps the bubble just below the top reader bar (status inset + toolbar). */
	fun setTopInset(px: Int) {
		if (px == topInsetPx) return
		topInsetPx = px
		bubble.layoutParams = bubbleLayoutParams()
	}

	/** Re-reads the toggle/size prefs (settings may have changed while reading). */
	fun refreshBubble() {
		bubble.layoutParams = bubbleLayoutParams()
		val padding = dp(10)
		bubble.setPadding(padding, padding, padding, padding)
		bubble.isVisible = toolsVisible && !isOpen && SourceCommentsPrefs.isEnabled(context)
		if (!SourceCommentsPrefs.isEnabled(context) && isOpen) {
			close()
		}
	}

	fun open(url: String, chapterTitle: String?) {
		currentUrl = url
		titleView.text = chapterTitle?.takeIf { it.isNotBlank() }
			?: context.getString(R.string.source_comments)
		if (!panel.isVisible) {
			panel.layoutParams = panelLayoutParams()
			panel.isVisible = true
			scrim.isVisible = true
			panel.translationX = panel.layoutParams.width.toFloat()
			panel.animate().translationX(0f).setDuration(240L).start()
			scrim.alpha = 0f
			scrim.animate().alpha(1f).setDuration(240L).start()
		}
		refreshBubble()
		onOpenChanged(true)
		if (webView.url != url) {
			webView.loadUrl(url)
		} else {
			webView.evaluateJavascript(COMMENTS_JS, null)
		}
	}

	fun close() {
		if (!panel.isVisible) return
		onOpenChanged(false)
		val width = panel.width.takeIf { it > 0 } ?: panel.layoutParams.width
		panel.animate().translationX(width.toFloat()).setDuration(200L)
			.withEndAction {
				panel.isVisible = false
				panel.translationX = 0f
				refreshBubble()
			}.start()
		scrim.animate().alpha(0f).setDuration(200L)
			.withEndAction { scrim.isVisible = false }.start()
		refreshBubble()
	}

	/** True when the touch belongs to the bubble/panel and must not reach the reader gestures. */
	fun containsPoint(rawX: Int, rawY: Int): Boolean =
		(bubble.isVisible && bubble.hasGlobalPoint(rawX, rawY)) ||
			(panel.isVisible && panel.hasGlobalPoint(rawX, rawY)) ||
			(scrim.isVisible && scrim.hasGlobalPoint(rawX, rawY))

	fun destroy() {
		runCatching {
			webView.stopLoading()
			(webView.parent as? ViewGroup)?.removeView(webView)
			webView.destroy()
		}.onFailure { it.printStackTraceDebug() }
	}

	private companion object {

		/**
		 * Strips the site chrome around the comments and scrolls to the comment section, keeping
		 * the site's own comment styling. Deliberately generic and best-effort: if nothing matches,
		 * the chapter page simply shows as-is and the reader can scroll.
		 */
		val COMMENTS_JS = """
			(function() {
				try {
					if (window.__srCommentsDone) {
						var done = document.querySelector('[data-sr-comments]');
						if (done) { done.scrollIntoView({block:'start'}); return 'yes'; }
					}
					var selectors = [
						'#disqus_thread', '#disqus', 'iframe[src*="disqus.com"]',
						'#comments', '#comment', '.comments-area', '.comment-section',
						'[id*="comment" i]', '[class*="comment" i]',
						'iframe[src*="facebook.com/plugins/comments"]',
						'.fb-comments', '#cusdis_thread', '#remark42', '.utterances'
					];
					var target = null;
					for (var i = 0; i < selectors.length && !target; i++) {
						var els = document.querySelectorAll(selectors[i]);
						for (var j = 0; j < els.length; j++) {
							var r = els[j].getBoundingClientRect();
							// Skip tiny buttons/badges that merely mention comments.
							if (els[j].tagName === 'IFRAME' || r.height > 60 || els[j].children.length > 1) {
								target = els[j]; break;
							}
						}
					}
					if (!target) {
						var heads = document.querySelectorAll('h1,h2,h3,h4,div,span');
						for (var k = 0; k < heads.length; k++) {
							var t = (heads[k].textContent || '').trim();
							if (/^(comments?|discussion)$/i.test(t) && heads[k].children.length === 0) {
								target = heads[k].closest('section,div') || heads[k];
								break;
							}
						}
					}
					if (!target) return 'no';
					// Isolate: hide everything that is not an ancestor of the comments,
					// so chapter pages/header/ads never need scrolling past.
					var node = target;
					while (node && node !== document.body) {
						var parent = node.parentElement;
						if (parent) {
							for (var m = 0; m < parent.children.length; m++) {
								var sib = parent.children[m];
								if (sib !== node && sib.tagName !== 'SCRIPT' && sib.tagName !== 'STYLE') {
									sib.style.setProperty('display', 'none', 'important');
								}
							}
						}
						node = parent;
					}
					target.setAttribute('data-sr-comments', '1');
					window.__srCommentsDone = true;
					document.documentElement.style.setProperty('margin', '0', 'important');
					document.body.style.setProperty('margin', '0', 'important');
					setTimeout(function(){ target.scrollIntoView({block:'start'}); window.scrollTo(0,0); }, 100);
					return 'yes';
				} catch (e) { return 'no'; }
			})();
		""".trimIndent()
	}
}
