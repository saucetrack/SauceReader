package org.koitharu.kotatsu.stats.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.stats.domain.ReadingStats

/**
 * Renders the shareable Reading Recap card: a fixed-size navy image (the SauceReader theme
 * colour, whatever theme the app itself is in, so shared cards always look the same) with the
 * headline numbers of the period currently on the stats screen — total time, chapters, streak
 * and the most-read title. Drawn with Canvas rather than Compose so it is a plain bitmap the
 * share sheet can take, at a resolution that stays sharp when posted.
 */
fun createReadingRecapBitmap(context: Context, stats: ReadingStats): Bitmap {
	val resources = context.resources
	val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
	val canvas = Canvas(bitmap)
	val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)

	// Navy backdrop with a lighter wash towards the bottom.
	paint.shader = LinearGradient(
		0f,
		0f,
		0f,
		HEIGHT.toFloat(),
		NAVY_TOP,
		NAVY_BOTTOM,
		Shader.TileMode.CLAMP,
	)
	canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), paint)
	paint.shader = null

	// Accent splash bar under the title, echoing the book-and-splash icon.
	paint.color = ACCENT
	canvas.drawRoundRect(RectF(PADDING, 300f, PADDING + 180f, 316f), 8f, 8f, paint)

	paint.color = TEXT_PRIMARY
	paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
	paint.textSize = 92f
	canvas.drawText(resources.getString(R.string.reading_recap), PADDING, 220f, paint)

	paint.color = TEXT_SECONDARY
	paint.typeface = Typeface.DEFAULT
	paint.textSize = 44f
	canvas.drawText(resources.getString(stats.period.titleResId), PADDING, 386f, paint)

	// Headline: total time read in the period.
	paint.color = TEXT_SECONDARY
	paint.textSize = 40f
	canvas.drawText(resources.getString(R.string.total_read_time).uppercase(), PADDING, 520f, paint)
	paint.color = TEXT_PRIMARY
	paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
	paint.textSize = 150f
	canvas.drawText(formatDurationShort(resources, stats.totalDuration), PADDING, 672f, paint)

	// Stat tiles: chapters, streak, days read.
	val tiles = listOf(
		stats.chapters.toString() to resources.getString(R.string.stats_chapters_read),
		stats.currentStreak.toString() to resources.getString(R.string.stats_day_streak),
		stats.activeDays.toString() to resources.getString(R.string.stats_active_days_short),
	)
	val tileWidth = (WIDTH - PADDING * 2 - TILE_GAP * (tiles.size - 1)) / tiles.size
	tiles.forEachIndexed { index, (value, label) ->
		val left = PADDING + index * (tileWidth + TILE_GAP)
		paint.color = TILE_BACKGROUND
		canvas.drawRoundRect(RectF(left, 760f, left + tileWidth, 980f), 36f, 36f, paint)
		paint.color = TEXT_PRIMARY
		paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
		paint.textSize = 84f
		canvas.drawText(value, left + 36f, 876f, paint)
		paint.color = TEXT_SECONDARY
		paint.typeface = Typeface.DEFAULT
		paint.textSize = 34f
		val ellipsized = TextUtils.ellipsize(label, paint, tileWidth - 72f, TextUtils.TruncateAt.END)
		canvas.drawText(ellipsized.toString(), left + 36f, 936f, paint)
	}

	// Most-read title of the period (records arrive biggest first; the trailing "other" bucket
	// has no manga and is skipped).
	val topRecord = stats.records.firstOrNull { it.manga != null }
	if (topRecord?.manga != null) {
		paint.color = TEXT_SECONDARY
		paint.typeface = Typeface.DEFAULT
		paint.textSize = 40f
		canvas.drawText(resources.getString(R.string.stats_top_manga).uppercase(), PADDING, 1096f, paint)
		paint.color = TEXT_PRIMARY
		paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
		paint.textSize = 64f
		val title = TextUtils.ellipsize(
			topRecord.manga.title,
			paint,
			WIDTH - PADDING * 2,
			TextUtils.TruncateAt.END,
		)
		canvas.drawText(title.toString(), PADDING, 1180f, paint)
		paint.color = ACCENT
		paint.typeface = Typeface.DEFAULT
		paint.textSize = 40f
		canvas.drawText(formatDurationShort(resources, topRecord.duration), PADDING, 1244f, paint)
	}

	paint.color = TEXT_SECONDARY
	paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
	paint.textSize = 36f
	canvas.drawText(resources.getString(R.string.app_name), PADDING, HEIGHT - 72f, paint)
	return bitmap
}

private const val WIDTH = 1080
private const val HEIGHT = 1350
private const val PADDING = 84f
private const val TILE_GAP = 28f

private const val NAVY_TOP = 0xFF0A1E3C.toInt()
private const val NAVY_BOTTOM = 0xFF12325E.toInt()
private const val TILE_BACKGROUND = 0xFF16345F.toInt()
private const val ACCENT = 0xFF38BDF8.toInt()
private const val TEXT_PRIMARY = 0xFFFFFFFF.toInt()
private const val TEXT_SECONDARY = 0xFFB9CBE4.toInt()
