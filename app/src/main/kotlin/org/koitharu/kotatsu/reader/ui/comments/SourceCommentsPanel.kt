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
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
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
	private var commentsGeneration = 0
	private var openState = false
	private var commentsReady = false
	private var watcherUrl: String? = null
	// URL currently shown in the panel; differs from currentUrl (the chapter's own
	// comments) after tapping a notification / other-chapter link inside the panel.
	private var displayedUrl: String? = null
	private var lastKnownUrl: String? = null
	// Own back stack: WebView history cannot be trusted here (SPA route changes swap
	// content inside the isolated, sibling-hidden DOM and strand the reader on a
	// white screen with no way back to the chapter comments - ZE, 2027-01-01).
	private val backStack = mutableListOf<String>()
	private var navPollGeneration = 0

	val isOpen: Boolean get() = openState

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

	private val loadingView = LinearLayout(context).apply {
		orientation = LinearLayout.VERTICAL
		gravity = Gravity.CENTER
		setBackgroundColor(NAVY)
		isVisible = false
		addView(ProgressBar(context))
		addView(
			TextView(context).apply {
				text = context.getString(R.string.source_comments_loading)
				setTextColor(Color.WHITE)
				gravity = Gravity.CENTER
				setPadding(dp(16), dp(16), dp(16), dp(16))
			},
		)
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
					loadFresh(displayedUrl ?: currentUrl ?: return@setOnClickListener)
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
					(displayedUrl ?: currentUrl)?.let { url ->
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
		// Hidden until comments are isolated: the reader never sees the chapter page flash.
		alpha = 0f
		if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
			runCatching {
				WebViewCompat.addDocumentStartJavaScript(this, EARLY_COMMENTS_JS, setOf("*"))
			}
		}
		webChromeClient = object : WebChromeClient() {
			override fun onProgressChanged(view: WebView?, newProgress: Int) {
				progressBar.progress = newProgress
				progressBar.isVisible = newProgress in 1..99
			}
		}
		webViewClient = object : WebViewClient() {
			override fun shouldOverrideUrlLoading(
				view: WebView?,
				request: WebResourceRequest?,
			): Boolean {
				val url = request?.url?.toString() ?: return false
				if (request.isForMainFrame && commentsReady && isRealNavigation(url)) {
					// Notification / other-chapter link tapped inside the comments:
					// load it fresh so its own comments get isolated, with the
					// chapter comments kept on our back stack.
					navigateTo(url)
					return true
				}
				return false
			}

			override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
				if (url != null && url != displayedUrl && isRealNavigation(url)) {
					// Redirect / full navigation we did not initiate: treat like a
					// tapped link so the watcher restarts instead of leaving the
					// early-hide opacity on a white screen forever.
					if (commentsReady) lastKnownUrl?.let { backStack.add(it) }
					displayedUrl = url
					commentsReady = false
					watcherUrl = null
					commentsGeneration++
					webView.alpha = 0f
					loadingView.isVisible = true
				}
				lastKnownUrl = url ?: lastKnownUrl
				errorView.isVisible = false
				// Fallback for WebViews without document-start scripts: hide + scroll to
				// the end immediately, so lazy comments start loading during page load.
				view?.evaluateJavascript(EARLY_COMMENTS_JS, null)
				view?.let { startCommentsWatcher(it) }
			}

			override fun onPageCommitVisible(view: WebView?, url: String?) {
				view?.evaluateJavascript(EARLY_COMMENTS_JS, null)
			}

			override fun onPageFinished(view: WebView?, url: String?) {
				progressBar.isVisible = false
				view?.let { startCommentsWatcher(it) }
			}

			override fun onReceivedError(
				view: WebView?,
				request: WebResourceRequest?,
				error: WebResourceError?,
			) {
				if (request?.isForMainFrame == true) {
					progressBar.isVisible = false
					loadingView.isVisible = false
					backToChapterView.isVisible = backStack.isNotEmpty()
					errorView.isVisible = true
				}
			}
		}
	}

	private val panel: LinearLayout = LinearLayout(context).apply {
		orientation = LinearLayout.VERTICAL
		setBackgroundColor(NAVY)
		elevation = dp(16).toFloat()
		visibility = View.INVISIBLE
		alpha = 0f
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
					loadingView,
					FrameLayout.LayoutParams(
						ViewGroup.LayoutParams.MATCH_PARENT,
						ViewGroup.LayoutParams.MATCH_PARENT,
					),
				)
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

	private val backToChapterView = TextView(context).apply {
		text = context.getString(R.string.source_comments_back_to_chapter)
		setTextColor(Color.WHITE)
		gravity = Gravity.CENTER
		setPadding(dp(16), dp(12), dp(16), dp(12))
		isVisible = false
		setOnClickListener { handleBack() }
	}

	init {
		errorView.addView(backToChapterView)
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

	/**
	 * Preloads the chapter page hidden in the background (reader open / chapter change),
	 * driving it to the comments so tapping the bubble opens straight onto them.
	 */
	fun preload(url: String, chapterTitle: String?) {
		if (!SourceCommentsPrefs.isEnabled(context) || openState) return
		if (currentUrl == url && (commentsReady || watcherUrl == url)) return
		currentUrl = url
		displayedUrl = url
		lastKnownUrl = url
		backStack.clear()
		commentsReady = false
		watcherUrl = null
		titleView.text = chapterTitle?.takeIf { it.isNotBlank() }
			?: context.getString(R.string.source_comments)
		panel.layoutParams = panelLayoutParams()
		panel.visibility = View.INVISIBLE
		panel.alpha = 0f
		webView.alpha = 0f
		loadingView.isVisible = true
		errorView.isVisible = false
		webView.loadUrl(url)
	}

	fun open(url: String, chapterTitle: String?) {
		val alreadyLoaded = currentUrl == url && webView.url != null
		if (!alreadyLoaded) {
			displayedUrl = url
			lastKnownUrl = url
			backStack.clear()
		}
		currentUrl = url
		titleView.text = chapterTitle?.takeIf { it.isNotBlank() }
			?: context.getString(R.string.source_comments)
		if (!openState) {
			openState = true
			panel.layoutParams = panelLayoutParams()
			panel.visibility = View.VISIBLE
			panel.alpha = 1f
			scrim.isVisible = true
			panel.translationX = panel.layoutParams.width.toFloat()
			panel.animate().translationX(0f).setDuration(240L).start()
			scrim.alpha = 0f
			scrim.animate().alpha(1f).setDuration(240L).start()
		}
		loadingView.isVisible = !commentsReady
		webView.alpha = if (commentsReady) 1f else 0f
		refreshBubble()
		onOpenChanged(true)
		startNavPoll()
		if (!alreadyLoaded) {
			commentsReady = false
			watcherUrl = null
			webView.loadUrl(url)
		} else if (!commentsReady) {
			startCommentsWatcher(webView)
		}
	}

	/**
	 * Starts the in-page watcher (scroll-to-end triggers, comment-button clicks, lazy-load
	 * retries) and polls its state. Only a real comment section counts as success; lazy
	 * placeholders such as Comix's "Comments load when you reach the end." keep it pending
	 * while the watcher simulates reaching the end. Cookies/session are untouched.
	 */
	private fun startCommentsWatcher(view: WebView) {
		if (commentsReady) return
		if (watcherUrl != null && watcherUrl == displayedUrl) return
		watcherUrl = displayedUrl
		val generation = ++commentsGeneration
		errorView.isVisible = false
		progressBar.isVisible = true
		loadingView.isVisible = true
		view.evaluateJavascript(commentsJs(generation), null)
		fun poll(remaining: Int) {
			view.postDelayed({
				if (generation != commentsGeneration) return@postDelayed
				view.evaluateJavascript("window.__srCommentsState || 'pending'") { result ->
					if (generation != commentsGeneration) return@evaluateJavascript
					when {
						result?.contains("yes") == true -> {
							commentsReady = true
							progressBar.isVisible = false
							loadingView.isVisible = false
							errorView.isVisible = false
							webView.alpha = 1f
						}
						result?.contains("limit") == true -> {
							progressBar.isVisible = false
							loadingView.isVisible = false
							errorText.text = context.getString(R.string.source_comments_limit)
							backToChapterView.isVisible = backStack.isNotEmpty()
							errorView.isVisible = true
						}
						result?.contains("no") == true || remaining <= 0 -> {
							progressBar.isVisible = false
							loadingView.isVisible = false
							errorText.text = context.getString(R.string.source_comments_not_found)
							backToChapterView.isVisible = backStack.isNotEmpty()
							errorView.isVisible = true
						}
						else -> poll(remaining - 1)
					}
				}
			}, 400L)
		}
		poll(75)
	}

	/** Anchor-only changes (comment permalinks) are not navigations. */
	private fun isRealNavigation(url: String): Boolean {
		val from = lastKnownUrl ?: displayedUrl ?: return false
		return url.substringBefore('#') != from.substringBefore('#')
	}

	private fun loadFresh(url: String) {
		displayedUrl = url
		lastKnownUrl = url
		commentsReady = false
		watcherUrl = null
		commentsGeneration++
		errorView.isVisible = false
		webView.alpha = 0f
		loadingView.isVisible = true
		webView.loadUrl(url)
	}

	private fun navigateTo(url: String) {
		(displayedUrl ?: lastKnownUrl)?.let { backStack.add(it) }
		loadFresh(url)
	}

	/**
	 * Android back while the panel is open: step back through in-panel navigations
	 * (notification -> other chapter comments -> this chapter's comments) and only
	 * close the panel when back at the chapter's own comments. Never stuck.
	 */
	fun handleBack() {
		val previous = backStack.removeLastOrNull()
		if (previous != null) {
			loadFresh(previous)
		} else {
			close()
		}
	}

	/**
	 * SPA sources (Comix) swap routes without a page load: the new route renders
	 * inside the isolated DOM whose siblings we hid, giving a white screen and no
	 * onPageStarted to restart the watcher. Poll the URL while open and reload
	 * any route change fresh, keeping the previous page on the back stack.
	 */
	private fun startNavPoll() {
		val generation = ++navPollGeneration
		fun poll() {
			webView.postDelayed({
				if (generation != navPollGeneration || !openState) return@postDelayed
				webView.evaluateJavascript("location.href") { result ->
					if (generation != navPollGeneration || !openState) return@evaluateJavascript
					val url = result?.trim('"')?.takeIf { it.startsWith("http") }
					if (url != null && commentsReady && isRealNavigation(url)) {
						navigateTo(url)
					} else if (url != null && !commentsReady) {
						lastKnownUrl = url
					}
					poll()
				}
			}, 600L)
		}
		poll()
	}

	fun close() {
		navPollGeneration++
		if (!openState) return
		openState = false
		onOpenChanged(false)
		val width = panel.width.takeIf { it > 0 } ?: panel.layoutParams.width
		panel.animate().translationX(width.toFloat()).setDuration(200L)
			.withEndAction {
				panel.visibility = View.INVISIBLE
				panel.alpha = 0f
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
			(openState && panel.hasGlobalPoint(rawX, rawY)) ||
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
		 * Document-start script: hides the page (layout preserved, so lazy-load observers
		 * still fire) and immediately drives every scroller to the end, repeatedly, so
		 * end-gated comments (Comix) start loading during page load instead of after it.
		 * The watcher removes the hide once comments are isolated; the WebView itself also
		 * stays alpha-0 until then, so no chapter flash is ever visible.
		 */
		val EARLY_COMMENTS_JS = """
			(function() {
				try {
					if (window.__srEarly) return;
					window.__srEarly = true;
					function hide() {
						if (!document.documentElement) return;
						if (!document.getElementById('sr-early-hide')) {
							var st = document.createElement('style');
							st.id = 'sr-early-hide';
							// Opacity, not visibility: visibility:hidden is inherited and
							// made every element fail the watcher's visible() check.
							st.textContent = 'html{opacity:0!important}';
							(document.head || document.documentElement).appendChild(st);
						}
					}
					hide();
					var tries = 0;
					var timer = setInterval(function() {
						hide();
						if (window.__srCommentsState === 'yes' || window.__srCommentsState === 'no' || ++tries > 80) {
							clearInterval(timer);
							return;
						}
						try {
							var all = document.querySelectorAll('body,main,section,div');
							var count = 0;
							for (var i = 0; i < all.length && count < 40; i++) {
								var el = all[i];
								if (el.scrollHeight > el.clientHeight + 240 && el.clientHeight > 120) {
									el.scrollTop = el.scrollHeight;
									try { el.dispatchEvent(new Event('scroll', {bubbles:true})); } catch (e) {}
									count++;
								}
							}
							var h = Math.max(document.body ? document.body.scrollHeight : 0,
								document.documentElement ? document.documentElement.scrollHeight : 0);
							window.scrollTo(0, h);
							try { window.dispatchEvent(new Event('scroll')); } catch (e) {}
						} catch (e) {}
					}, 300);
				} catch (e) {}
			})();
		""".trimIndent()

		/**
		 * In-page comments watcher. Lazy comment systems (Comix loads only at chapter end,
		 * Atsumaru behind a comment button / scroll sentinel) need the page driven to the
		 * end before anything exists to isolate, so this repeatedly: clicks comment
		 * toggles, scrolls every scrollable container to its bottom, and only isolates
		 * once a real comment section (composer, comment items, sort controls, or an
		 * explicit empty state) is present. Placeholders, icon buttons and recommendation
		 * rails never count. Site styling and session cookies are preserved.
		 */
		fun commentsJs(generation: Int): String = """
			(function() {
				try {
					var gen = $generation;
					var existing = document.querySelector('[data-sr-comments]');
					if (existing && window.__srCommentsState === 'yes') {
						existing.scrollIntoView({block:'start'});
						return 'yes';
					}
					if (window.__srCommentsGen === gen && window.__srCommentsState === 'pending') {
						return 'pending';
					}
					window.__srCommentsGen = gen;
					window.__srCommentsState = 'pending';
					var started = Date.now();
					var clicked = (typeof WeakSet !== 'undefined') ? new WeakSet() : null;

					function txt(el) { return ((el && el.textContent) || '').replace(/\s+/g, ' ').trim(); }
					function meta(el) {
						return ((el.id || '') + ' ' + (el.className && el.className.baseVal !== undefined ? el.className.baseVal : (el.className || '')) + ' ' +
							(el.getAttribute && (el.getAttribute('data-testid') || '')) + ' ' +
							(el.getAttribute && (el.getAttribute('aria-label') || ''))).toLowerCase();
					}
					function visible(el) {
						if (!el || !el.getBoundingClientRect) return false;
						var r = el.getBoundingClientRect();
						var s = window.getComputedStyle ? getComputedStyle(el) : null;
						// Deliberately ignore visibility/opacity: the page is hidden
						// (early-hide + alpha-0 preload) while we detect comments.
						return r.width > 40 && r.height > 24 && (!s || s.display !== 'none');
					}
					function isPlaceholder(t) {
						return /comments? (load|will load|appear)|load when you reach|reach the end|scroll (down )?to (load|see|view).*comment/i.test(t);
					}
					function fieldHint(f) {
						return (((f.getAttribute && f.getAttribute('placeholder')) || '') + ' ' +
							((f.getAttribute && f.getAttribute('data-placeholder')) || '') + ' ' +
							((f.getAttribute && f.getAttribute('aria-placeholder')) || '') + ' ' +
							((f.getAttribute && f.getAttribute('aria-label')) || '') + ' ' +
							((f.getAttribute && f.getAttribute('title')) || '') + ' ' + meta(f)).toLowerCase();
					}
					function isComposerField(f) {
						// Atsumaru's "Share your thoughts..." box is a contenteditable
						// with data-placeholder, not a textarea/placeholder: the old
						// check missed it and isolation hid the composer entirely.
						if (/comment|reply|discuss|join|share your|write a|type here/.test(fieldHint(f))) return true;
						if (f.tagName === 'TEXTAREA') return true;
						var editable = f.isContentEditable || (f.getAttribute && f.getAttribute('role') === 'textbox');
						if (!editable) return false;
						if (/composer|editor|comment.*input|input.*comment/.test(meta(f))) return true;
						var node = f.parentElement;
						for (var up = 0; up < 4 && node; up++) {
							var btns = node.querySelectorAll ? node.querySelectorAll('button,[role="button"]') : [];
							for (var i = 0; i < btns.length; i++) {
								var label = (((btns[i].getAttribute && btns[i].getAttribute('aria-label')) || '') + ' ' +
									((btns[i].getAttribute && btns[i].getAttribute('title')) || '') + ' ' + txt(btns[i])).toLowerCase();
								if (/^\s*(send|post|comment|reply)\s*$/.test(label)) return true;
							}
							node = node.parentElement;
						}
						return false;
					}
					function hasComposer(el) {
						var fields = el.querySelectorAll('textarea,[contenteditable],[role="textbox"],input[type="text"]');
						for (var i = 0; i < fields.length; i++) {
							if (isComposerField(fields[i])) return true;
						}
						return false;
					}
					function hasSortControls(el) {
						var t = txt(el);
						return t.length < 600 && /\b(relevant|top comments?|best comments?|sort by)\b/i.test(t) &&
							!!el.querySelector('button,select,[role="button"],[role="tab"]');
					}
					function bigImageCount(el) {
						var n = 0;
						var imgs = el.querySelectorAll ? el.querySelectorAll('img') : [];
						for (var i = 0; i < imgs.length; i++) {
							var r = imgs[i].getBoundingClientRect();
							if (r.width > 220 && r.height > 300) n++;
						}
						return n;
					}
					function isChapterPage(el) {
						// The whole chapter container can outscore the real comments
						// (it contains them, plus composer/items) - MangaGeko bug:
						// it got isolated and revealed from the top. Chapter chrome
						// text + many page images marks it as the page, not comments.
						// Comment sections with big user images (Comix) have no
						// chapter chrome, so they are unaffected.
						var t = txt(el);
						if (/start reading|you'?re reading|you are reading|enjoy reading here/i.test(t) && bigImageCount(el) > 2) return true;
						var pageImgs = 0;
						var imgs = el.querySelectorAll ? el.querySelectorAll('img') : [];
						for (var i = 0; i < imgs.length; i++) {
							if (/page\s*\d+/i.test(imgs[i].alt || '')) pageImgs++;
						}
						return pageImgs > 3 && bigImageCount(el) > 3;
					}
					function hasLoginPrompt(el) {
						return /sign in to comment|log in to comment|login to comment|sign up to comment|join the discussion/i.test(txt(el));
					}
					function score(el) {
						var tag = el.tagName;
						if (tag === 'IFRAME') {
							// Comment iframes often start at 0 height before loading.
							return /disqus|facebook\.com\/plugins\/comments|cusdis|remark42|utterances/.test(el.src || '') ? 30 : -999;
						}
						if (!visible(el)) return -999;
						if (isChapterPage(el)) return -999;
						if (tag === 'BUTTON' || tag === 'A' || tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return -999;
						var t = txt(el);
						if (isPlaceholder(t) && t.length < 400) return -999;
						var s = 0;
						var m = meta(el);
						if (/comment|discussion/.test(m)) s += 3;
						if (/(^|\s)comments?\s*(\(\d+\))?(\s|:)/i.test(t.slice(0, 120))) s += 4;
						if (hasComposer(el)) s += 7;
						var items = el.querySelectorAll('[class*="comment" i],[id*="comment" i],[data-testid*="comment" i]');
						var realItems = 0;
						for (var i = 0; i < items.length; i++) {
							if (items[i] !== el && visible(items[i]) && txt(items[i]).length > 8 &&
								items[i].tagName !== 'BUTTON' && items[i].tagName !== 'A') realItems++;
						}
						s += Math.min(realItems, 6) * 2;
						if (/\b(newest|oldest|best|top comments?|sort by)\b/i.test(t)) s += 3;
						if (/\b(reply|replies)\b/i.test(t) && /\b(like|upvote|report|ago)\b/i.test(t)) s += 4;
						if (/no comments? yet|be the first to comment|no discussion yet/i.test(t)) s += 8;
						if (/sign in to comment|log in to comment|login to comment/i.test(t)) s += 6;
						// Native comment systems with hashed classes (MangaDot):
						// no comment-ish class names at all, but a Comments heading
						// plus composer / sign-in / empty-state / reply signals.
						var heads2 = el.querySelectorAll ? el.querySelectorAll('h1,h2,h3,h4,[role="heading"]') : [];
						for (var h = 0; h < heads2.length; h++) {
							if (/^comments?\b/i.test(txt(heads2[h])) &&
								(hasComposer(el) || hasLoginPrompt(el) ||
									/no comments? yet|be the first/i.test(t) ||
									(/\breply\b/i.test(t) && /\bago\b/i.test(t)))) { s += 10; break; }
						}
						var r = el.getBoundingClientRect();
						if (r.height > 140) s += 2;
						if (r.height > 420) s += 2;
						if (/continue reading|recommended|you may also like|more like this/i.test(t) && !hasComposer(el)) s -= 12;
						if (bigImageCount(el) > 6) s -= 14;
						return s;
					}
					function findComments() {
						var seen = [];
						var candidates = [];
						function add(el) {
							if (el && seen.indexOf(el) === -1) { seen.push(el); candidates.push(el); }
						}
						var selectors = [
							'#disqus_thread', '#disqus', 'iframe[src*="disqus.com"]',
							'#comments', '.comments-area', '.comment-section', '#cusdis_thread',
							'#remark42', '.utterances', '.fb-comments',
							'section[id*="comment" i]', 'section[class*="comment" i]',
							'div[id*="comment" i]', 'div[class*="comment" i]',
							'div[id*="discussion" i]', 'div[class*="discussion" i]',
							'section[id*="discussion" i]', 'section[class*="discussion" i]',
							'section[id*="comments" i]', 'section[class*="comments" i]',
							'[data-testid*="comment" i]'
						];
						for (var i = 0; i < selectors.length; i++) {
							var els = document.querySelectorAll(selectors[i]);
							for (var j = 0; j < els.length; j++) add(els[j]);
						}
						var heads = document.querySelectorAll('h1,h2,h3,h4,[role="heading"]');
						for (var k = 0; k < heads.length; k++) {
							if (/^(comments?|discussion)\b/i.test(txt(heads[k]))) {
								var node = heads[k];
								for (var up = 0; up < 5 && node; up++) { add(node); node = node.parentElement; }
							}
						}
						var fields = document.querySelectorAll('textarea,[contenteditable],[role="textbox"],input[type="text"]');
						for (var f = 0; f < fields.length; f++) {
							if (isComposerField(fields[f])) {
								var n = fields[f];
								for (var u = 0; u < 6 && n; u++) { add(n); n = n.parentElement; }
							}
						}
						var best = null;
						var bestScore = 7;
						for (var c = 0; c < candidates.length; c++) {
							var sc = score(candidates[c]);
							if (sc > bestScore) { bestScore = sc; best = candidates[c]; }
						}
						if (best) return best;
						// Fallback (the pre-strict behaviour that worked on MangaGeko
						// etc.): after a short grace period for lazy systems to load,
						// accept a substantial known-selector container even if it
						// lacks composer/sort/reply signals. Placeholders, buttons
						// and recommendation rails still never count.
						if (Date.now() - started < 2800) return null;
						var fallback = null;
						var fallbackHeight = 60;
						for (var d = 0; d < candidates.length; d++) {
							var el = candidates[d];
							var tag = el.tagName;
							if (tag === 'BUTTON' || tag === 'A' || tag === 'INPUT' ||
								tag === 'TEXTAREA' || tag === 'SELECT') continue;
							var hasCommentsHeading = false;
							var hh = el.querySelectorAll ? el.querySelectorAll('h1,h2,h3,h4,[role="heading"]') : [];
							for (var q = 0; q < hh.length; q++) {
								if (/^comments?\b/i.test(txt(hh[q]))) { hasCommentsHeading = true; break; }
							}
							if (!hasCommentsHeading &&
								!/comment|discussion|disqus|cusdis|remark42|utterances|fb-comments/.test(meta(el)) &&
								tag !== 'IFRAME') continue;
							if (isChapterPage(el)) continue;
							var t = txt(el);
							if (isPlaceholder(t) && t.length < 400) continue;
							if (/continue reading|recommended|you may also like|more like this/i.test(t) &&
								!hasComposer(el)) continue;
							var r = el.getBoundingClientRect();
							if ((r.height > fallbackHeight || el.children.length > 1) && r.width > 40) {
								if (r.height >= fallbackHeight) {
									fallbackHeight = r.height;
									fallback = el;
								}
							}
						}
						return fallback;
					}
					function bestContainer(target) {
						var chosen = target;
						var targetText = txt(target).length;
						var node = target.parentElement;
						for (var i = 0; i < 5 && node && node !== document.body; i++) {
							var t = txt(node);
							if (/continue reading|recommended|you may also like/i.test(t)) break;
							if (isChapterPage(node)) break;
							// Climb only to pick up a heading/composer sitting just
							// outside the list; a big text jump means chapter content.
							if (t.length > targetText + 1600) break;
							if ((hasComposer(node) || hasLoginPrompt(node) || /^comments?\b/i.test(t.slice(0, 120))) && score(node) >= 8) {
								chosen = node;
							}
							node = node.parentElement;
						}
						return chosen;
					}
					function keepableSibling(sib) {
						// Composer / login-to-comment often sits as a sibling of the
						// comment list (Atsumaru): hiding it left nowhere to comment.
						if (!sib.querySelectorAll) return false;
						if (isChapterPage(sib) || bigImageCount(sib) > 2) return false;
						if (txt(sib).length > 2500) return false;
						if (hasComposer(sib) || hasLoginPrompt(sib)) return true;
						// Sort bar / comments header tab sitting beside the list
						// (Atsumaru: Relevant sort above the comments).
						if (hasSortControls(sib)) return true;
						var t = txt(sib);
						return t.length < 300 && /^comments?\b/i.test(t) &&
							!!sib.querySelector('button,[role="button"],[role="tab"]');
					}
					function revealComposer(rootEl) {
						// Composer may render after isolation, inside a hidden branch.
						// Surgically unhide only its ancestor chain, re-hiding the
						// other branches at each level so the chapter stays hidden.
						var fields = document.querySelectorAll('textarea,[contenteditable],[role="textbox"]');
						var anchor = null;
						for (var i = 0; i < fields.length; i++) {
							if (isComposerField(fields[i])) {
								anchor = fields[i];
								break;
							}
						}
						if (!anchor) {
							var els = document.querySelectorAll('div,p,span,a,button');
							for (var j = 0; j < els.length; j++) {
								if (hasLoginPrompt(els[j]) && txt(els[j]).length < 300) { anchor = els[j]; break; }
							}
						}
						if (!anchor || rootEl.contains(anchor)) return;
						var container = anchor;
						for (var up = 0; up < 2 && container.parentElement &&
							!isChapterPage(container.parentElement) &&
							txt(container.parentElement).length < 2500; up++) {
							container = container.parentElement;
						}
						var node = container;
						while (node && node !== document.body) {
							if (node.style) node.style.removeProperty('display');
							var parent = node.parentElement;
							if (parent) {
								for (var k = 0; k < parent.children.length; k++) {
									var sib = parent.children[k];
									if (sib === node || sib.contains(rootEl) || sib.contains(container)) continue;
									if (sib.tagName === 'SCRIPT' || sib.tagName === 'STYLE') continue;
									if (keepableSibling(sib)) continue;
									sib.style.setProperty('display', 'none', 'important');
								}
							}
							node = parent;
						}
					}
					function isolate(target) {
						var rootEl = bestContainer(target);
						var node = rootEl;
						while (node && node !== document.body) {
							var parent = node.parentElement;
							if (parent) {
								for (var i = 0; i < parent.children.length; i++) {
									var sib = parent.children[i];
									if (sib !== node && sib.tagName !== 'SCRIPT' && sib.tagName !== 'STYLE' && !keepableSibling(sib)) {
										sib.style.setProperty('display', 'none', 'important');
									}
								}
							}
							if (node.style) {
								// Fade-in-on-scroll sections (MangaDot) sit at
								// opacity 0 until their observer fires; we may
								// isolate before that, leaving a blank panel.
								node.style.setProperty('opacity', '1', 'important');
								node.style.setProperty('visibility', 'visible', 'important');
								node.style.setProperty('overflow', 'visible', 'important');
								node.style.setProperty('max-height', 'none', 'important');
								node.style.setProperty('height', 'auto', 'important');
								node.style.setProperty('max-width', '100%', 'important');
								node.style.setProperty('transform', 'none', 'important');
							}
							node = parent;
						}
						rootEl.setAttribute('data-sr-comments', '1');
						var early = document.getElementById('sr-early-hide');
						if (early) early.remove();
						document.documentElement.style.setProperty('opacity', '1', 'important');
						if (document.body) document.body.style.setProperty('opacity', '1', 'important');
						document.documentElement.style.setProperty('margin', '0', 'important');
						if (document.body) document.body.style.setProperty('margin', '0', 'important');
						try { revealComposer(rootEl); } catch (e) {}
						var keeperTries = 0;
						var keeper = setInterval(function() {
							try { revealComposer(rootEl); } catch (e) {}
							if (++keeperTries > 28) clearInterval(keeper);
						}, 700);
						setTimeout(function() {
							// Scroll to the comments themselves, never page top:
							// scrollTo(0,0) revealed the chapter start on MangaGeko.
							var y = rootEl.getBoundingClientRect().top + (window.scrollY || 0);
							window.scrollTo(0, Math.max(0, y - 8));
						}, 120);
					}
					function clickCommentToggles() {
						var els = document.querySelectorAll('button,[role="button"],a');
						for (var i = 0; i < els.length; i++) {
							var el = els[i];
							if (clicked && clicked.has(el)) continue;
							var label = ((el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '') + ' ' +
								(el.getAttribute('data-testid') || '') + ' ' + meta(el) + ' ' + txt(el)).toLowerCase();
							if (!/comment|discussion/.test(label)) continue;
							if (/post|submit|send|login|log in|sign in|share|report|delete|edit/.test(label)) continue;
							if (!visible(el)) continue;
							if (clicked) clicked.add(el);
							try { el.click(); } catch (e) {}
						}
					}
					function scrollToEnd() {
						var all = document.querySelectorAll('body,main,section,div');
						var count = 0;
						for (var i = 0; i < all.length && count < 40; i++) {
							var el = all[i];
							if (el.scrollHeight > el.clientHeight + 240 && el.clientHeight > 120) {
								el.scrollTop = el.scrollHeight;
								try { el.dispatchEvent(new Event('scroll', {bubbles:true})); } catch (e) {}
								count++;
							}
						}
						var h = Math.max(document.body ? document.body.scrollHeight : 0,
							document.documentElement ? document.documentElement.scrollHeight : 0);
						window.scrollTo(0, h);
						try { window.dispatchEvent(new Event('scroll')); } catch (e) {}
						try { document.dispatchEvent(new Event('scroll')); } catch (e) {}
						var placeholders = document.querySelectorAll('div,p,span,section');
						for (var j = 0; j < placeholders.length; j++) {
							if (isPlaceholder(txt(placeholders[j])) && txt(placeholders[j]).length < 200) {
								placeholders[j].scrollIntoView({block:'end'});
								break;
							}
						}
					}
					function tick() {
						if (window.__srCommentsGen !== gen) return;
						// Chapter-cap page (BatCave): stop driving the page, retrying extends the cap.
						if (/chapter limit reached|too many requests|rate.?limit/i.test(txt(document.body).slice(0, 2000))) {
							window.__srCommentsState = 'limit';
							return;
						}
						var target = null;
						try { target = findComments(); } catch (e) {}
						if (target && !isChapterPage(target)) {
							isolate(target);
							window.__srCommentsState = 'yes';
							return;
						}
						if (Date.now() - started > 24000) {
							window.__srCommentsState = 'no';
							return;
						}
						try { clickCommentToggles(); } catch (e) {}
						try { scrollToEnd(); } catch (e) {}
						setTimeout(tick, 700);
					}
					tick();
					return 'pending';
				} catch (e) {
					window.__srCommentsState = 'no';
					return 'no';
				}
			})();
		""".trimIndent()
	}
}
