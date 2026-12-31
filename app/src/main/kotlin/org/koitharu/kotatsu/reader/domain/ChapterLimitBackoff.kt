package org.koitharu.kotatsu.reader.domain

/**
 * Some sources cap chapter opens (BatCave: "Chapter limit reached, try again in
 * 10 minutes"). Automatic prefetch of the next/previous chapter counts toward
 * that cap, and retrying on every page turn only extends it. When a chapter
 * load fails with a limit-style error, automatic loads for that chapter pause
 * for the source's stated wait (default 10 minutes); an explicit user open
 * always goes through.
 */
object ChapterLimitBackoff {

	private const val DEFAULT_COOLDOWN_MS = 10 * 60 * 1000L
	private const val MAX_COOLDOWN_MS = 30 * 60 * 1000L

	private val limitPattern = Regex(
		"chapter limit|rate.?limit|too many (requests|chapters)|limit reached|try again in \\d+\\s*(minute|second)",
		RegexOption.IGNORE_CASE,
	)
	private val waitPattern = Regex(
		"try again in (\\d+)\\s*(minute|second)",
		RegexOption.IGNORE_CASE,
	)

	private val cooldownUntil = HashMap<Long, Long>()

	fun isLimitError(error: Throwable?): Boolean {
		var current = error
		while (current != null) {
			val message = current.message.orEmpty()
			if (limitPattern.containsMatchIn(message)) return true
			if (current.javaClass.simpleName.contains("TooManyRequest", ignoreCase = true)) return true
			current = current.cause
		}
		return false
	}

	/** Records a limit failure for [chapterId]; returns true if it was one. */
	@Synchronized
	fun recordFailure(chapterId: Long, error: Throwable): Boolean {
		if (!isLimitError(error)) return false
		var waitMs = DEFAULT_COOLDOWN_MS
		var current: Throwable? = error
		while (current != null) {
			val match = waitPattern.find(current.message.orEmpty())
			if (match != null) {
				val amount = match.groupValues[1].toLongOrNull() ?: 0L
				waitMs = if (match.groupValues[2].startsWith("minute", ignoreCase = true)) {
					amount * 60 * 1000L
				} else {
					amount * 1000L
				}
				break
			}
			current = current.cause
		}
		cooldownUntil[chapterId] = System.currentTimeMillis() + waitMs.coerceIn(60_000L, MAX_COOLDOWN_MS)
		return true
	}

	@Synchronized
	fun isCoolingDown(chapterId: Long): Boolean {
		val until = cooldownUntil[chapterId] ?: return false
		if (System.currentTimeMillis() >= until) {
			cooldownUntil.remove(chapterId)
			return false
		}
		return true
	}

	@Synchronized
	fun clear(chapterId: Long) {
		cooldownUntil.remove(chapterId)
	}
}
