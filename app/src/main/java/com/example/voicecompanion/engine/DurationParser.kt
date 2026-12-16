package com.example.voicecompanion.engine

import java.util.Locale

/** The lengths of time found in a phrase, and the phrase with each one replaced by [MARKER]. */
internal class ExtractedDuration(val seconds: Long, val rest: String, val count: Int)

internal object DurationParser {
    const val MARKER = "<d>"
    const val MIN_SECONDS = 1L
    const val MAX_SECONDS = 24L * 60 * 60

    private const val NUMBER = "(\\d+(?:\\.\\d+)?|an?)"
    private const val UNIT = "(hours?|hrs?|minutes?|mins?|seconds?|secs?)"

    private val andAHalfAfter = Regex("\\b$NUMBER\\s*(hour|minute)s?\\s+and\\s+a\\s+half\\b")
    private val andAHalfBefore = Regex("\\b(\\d+)\\s+and\\s+a\\s+half\\s+(hour|minute)s?\\b")
    private val half = Regex("\\bhalf\\s+(?:an?\\s+)?(hour|minute)s?\\b")
    private val quarter = Regex("\\b(?:a\\s+)?quarter\\s+(?:of\\s+an?\\s+)?(hour|minute)s?\\b")
    private val duration = Regex("\\b$NUMBER(?:\\s+|(?<=\\d))$UNIT\\b")
    private val adjacentMarkers = Regex("${Regex.escape(MARKER)}(?:\\s*(?:and|,)?\\s*${Regex.escape(MARKER)})+")

    private fun number(text: String): Double = if (text == "a" || text == "an") 1.0 else text.toDouble()

    private fun unitSeconds(unit: String): Long = when (unit[0]) {
        'h' -> 3600L
        'm' -> 60L
        else -> 1L
    }

    /** Finds every length of time in [raw]. Returns null when there is none. */
    fun extract(raw: String): ExtractedDuration? {
        var s = NumberWords.replaceWords(raw.lowercase(Locale.ROOT))
        s = andAHalfAfter.replace(s) { "${number(it.groupValues[1]) + 0.5} ${it.groupValues[2]}s" }
        s = andAHalfBefore.replace(s) { "${it.groupValues[1].toDouble() + 0.5} ${it.groupValues[2]}s" }
        s = half.replace(s) { "0.5 ${it.groupValues[1]}s" }
        s = quarter.replace(s) { "0.25 ${it.groupValues[1]}s" }
        var total = 0.0
        var found = 0
        s = duration.replace(s) {
            total += number(it.groupValues[1]) * unitSeconds(it.groupValues[2])
            found++
            MARKER
        }
        if (found == 0) return null
        val merged = adjacentMarkers.replace(s, MARKER)
        val count = Regex.escape(MARKER).toRegex().findAll(merged).count()
        val rest = merged.replace(Regex("\\s+"), " ").trim()
        val seconds = Math.round(total.coerceAtMost(1e12))
        return ExtractedDuration(seconds, rest, count)
    }

    /** Total seconds in [raw], or null when no length of time is present. */
    fun parse(raw: String): Long? = extract(raw)?.seconds

    /** "1 hour, 2 minutes and 3 seconds" */
    fun humanize(totalSeconds: Long): String {
        val hours = totalSeconds / 3600
        val minutes = totalSeconds % 3600 / 60
        val seconds = totalSeconds % 60
        val parts = ArrayList<String>()
        if (hours > 0) parts += if (hours == 1L) "1 hour" else "$hours hours"
        if (minutes > 0) parts += if (minutes == 1L) "1 minute" else "$minutes minutes"
        if (seconds > 0 || parts.isEmpty()) parts += if (seconds == 1L) "1 second" else "$seconds seconds"
        return if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    }
}
