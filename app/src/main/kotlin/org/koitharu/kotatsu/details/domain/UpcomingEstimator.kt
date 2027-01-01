package org.koitharu.kotatsu.details.domain

import kotlin.math.sqrt

/**
 * Estimates when the next chapter of a series will appear, from chapter upload dates.
 *
 * Pure and deliberately conservative: an estimate is only returned when the recent
 * release cadence is regular enough to trust. Callers pass the upload dates of a
 * single branch/scanlator (already normalised to epoch millis); mixing branches
 * would shrink the intervals and produce a bogus cadence.
 */
object UpcomingEstimator {

	/** A reliable estimate: [nextReleaseMillis] is when the next chapter is expected. */
	data class Estimate(
		val nextReleaseMillis: Long,
		val medianIntervalMillis: Long,
		val datedChapters: Int,
	)

	/** Fewer dated chapters than this gives too few intervals to judge a cadence. */
	private const val MIN_DATED_CHAPTERS = 4

	/** Only the most recent releases count, so an old schedule change does not skew the median. */
	private const val MAX_RECENT_CHAPTERS = 12

	/** Interval coefficient of variation (stddev / mean) above this is too irregular to predict. */
	private const val MAX_INTERVAL_CV = 0.5

	/** Cadences faster than this are bulk uploads, not a release schedule. */
	private const val MIN_INTERVAL_MS = 12L * 60 * 60 * 1000

	/** Dates slightly ahead of now are timezone/clock skew, not future releases. */
	private const val FUTURE_SKEW_MS = 24L * 60 * 60 * 1000

	/**
	 * Returns an [Estimate], or null when no reliable prediction can be made:
	 * fewer than [MIN_DATED_CHAPTERS] dated chapters, an irregular cadence
	 * (interval CV above [MAX_INTERVAL_CV]), or the series is already more than
	 * two median intervals past its last chapter (likely on hiatus or dropped,
	 * so the estimated next release is not within 2x the interval).
	 */
	fun estimate(uploadDatesMillis: List<Long>, nowMillis: Long = System.currentTimeMillis()): Estimate? {
		// Distinct dates: chapters released together (or bulk-uploaded) are one release.
		val dates = uploadDatesMillis
			.filter { it > 0L && it <= nowMillis + FUTURE_SKEW_MS }
			.distinct()
			.sorted()
			.takeLast(MAX_RECENT_CHAPTERS)
		if (dates.size < MIN_DATED_CHAPTERS) return null

		val intervals = dates.zipWithNext { previous, next -> next - previous }
		val medianInterval = median(intervals)
		if (medianInterval < MIN_INTERVAL_MS) return null
		if (coefficientOfVariation(intervals) > MAX_INTERVAL_CV) return null

		val lastRelease = dates.last()
		val nextRelease = lastRelease + medianInterval
		// Overdue by more than another whole interval: do not keep promising a date.
		if (nowMillis > lastRelease + 2 * medianInterval) return null
		return Estimate(
			nextReleaseMillis = nextRelease,
			medianIntervalMillis = medianInterval,
			datedChapters = dates.size,
		)
	}

	private fun median(values: List<Long>): Long {
		val sorted = values.sorted()
		val middle = sorted.size / 2
		return if (sorted.size % 2 == 1) {
			sorted[middle]
		} else {
			// Overflow-safe midpoint of the two central intervals.
			sorted[middle - 1] + (sorted[middle] - sorted[middle - 1]) / 2
		}
	}

	private fun coefficientOfVariation(values: List<Long>): Double {
		val mean = values.average()
		if (mean <= 0.0) return Double.POSITIVE_INFINITY
		val variance = values.sumOf { value ->
			val deviation = value - mean
			deviation * deviation
		} / values.size
		return sqrt(variance) / mean
	}
}
