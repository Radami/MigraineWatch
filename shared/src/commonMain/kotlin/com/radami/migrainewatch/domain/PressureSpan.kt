package com.radami.migrainewatch.domain

import kotlin.time.Instant

/**
 * Anything with a time span and a direction: a raw 24-hour window, a detected event, or a
 * warning already sent. Lets every stage compare them with one rule, [isSameEventAs].
 */
interface PressureSpan {
    val start: Instant
    val end: Instant
    val direction: PressureDirection
}

/**
 * Whether two spans are the same event: same direction and overlapping in time, even by one
 * moment.
 *
 * [AlertDetector] merges windows with it, and warnings are matched to the forecast with it, so
 * both agree on what one event is. Overlap rather than nearness of start: a refreshed forecast
 * can stretch or shift an event without it becoming a new one.
 */
fun PressureSpan.isSameEventAs(other: PressureSpan): Boolean {
    if (direction != other.direction) return false

    return start <= other.end && other.start <= end
}
