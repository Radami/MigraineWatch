package com.radami.migrainewatch.domain

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateRange
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * One pressure event.
 *
 * @param start actual pressure peak/trough, so shading covers the whole rise or drop.
 * @param delta the largest swing in any 24-hour window of the event (not start-to-end), since
 *   that is what the threshold is tested against.
 */
data class AlertWindow(
    override val start: Instant,
    override val end: Instant,
    val delta: Float,
    override val direction: PressureDirection
) : PressureSpan

object AlertDetector {

    /** The span each sliding window covers; the threshold is a swing within this long. */
    private val SLIDING_WINDOW: Duration = 24.hours

    fun detect(samples: List<PressureSample>, thresholdHpa: Float): List<AlertWindow> {
        if (samples.size < 2) return emptyList()

        // Step 1: collect every qualifying 24-hour sliding window.
        data class RawWindow(
            override val start: Instant,
            override val end: Instant,
            val delta: Float,
            override val direction: PressureDirection
        ) : PressureSpan
        val raw = mutableListOf<RawWindow>()
        for (i in samples.indices) {
            val start = samples[i].time
            val end = start + SLIDING_WINDOW
            val window = samples.filter { it.time in start..end }
            if (window.size < 2) continue
            val maxSample = window.maxByOrNull { it.pressureMsl }!!
            val minSample = window.minByOrNull { it.pressureMsl }!!
            val delta = maxSample.pressureMsl - minSample.pressureMsl
            if (delta < thresholdHpa) continue
            // Direction comes from the position of the extremes (peak before trough = drop),
            // matching step 3. Using first/last reading instead is fragile with noisy data
            // and can produce duplicate alerts.
            val direction =
                if (maxSample.time <= minSample.time) PressureDirection.DROP
                else PressureDirection.RISE
            raw.add(RawWindow(start, end, delta, direction))
        }
        if (raw.isEmpty()) return emptyList()

        // Step 2: merge windows that are the same event into one. Opposite directions stay
        // separate as distinct events.
        val mergedRaw = mutableListOf<RawWindow>()
        var current = raw.first()
        for (next in raw.drop(1)) {
            if (next.isSameEventAs(current)) {
                current = current.copy(
                    end = maxOf(current.end, next.end),
                    delta = maxOf(current.delta, next.delta)
                )
            } else {
                mergedRaw.add(current)
                current = next
            }
        }
        mergedRaw.add(current)

        // Step 3: pin start/end to the actual pressure extremes in the merged window, not the
        // sliding-window boundaries. Delta still comes from `w.delta` (step 1's 24h swing), not
        // the extremes' own swing, since the merged window can span well over a day.
        // Pinned events of the same direction never overlap, so nothing is left to merge.
        return mergedRaw.map { w ->
            val window = samples.filter { it.time in w.start..w.end }
            val maxSample = window.maxByOrNull { it.pressureMsl }!!
            val minSample = window.minByOrNull { it.pressureMsl }!!
            val (start, end, direction) = if (maxSample.time <= minSample.time) {
                Triple(maxSample.time, minSample.time, PressureDirection.DROP)
            } else {
                Triple(minSample.time, maxSample.time, PressureDirection.RISE)
            }
            AlertWindow(start, end, w.delta, direction)
        }.sortedBy { it.start }
    }

    /**
     * The span of days [alert] spends any time in, first to last. Test whether a single day is
     * touched with `day in daysTouched(alert, zone)`.
     */
    fun daysTouched(alert: AlertWindow, zone: TimeZone): LocalDateRange {
        val firstDay = alert.start.toLocalDateTime(zone).date
        val endDay = alert.end.toLocalDateTime(zone).date

        // An alert ending exactly at midnight spends no time in that day, so it doesn't count
        // unless the window spans at least two days.
        val endsAtMidnight = alert.end == endDay.atStartOfDayIn(zone)
        val lastDay =
            if (endsAtMidnight && endDay > firstDay) endDay.minus(1, DateTimeUnit.DAY) else endDay

        return firstDay..lastDay
    }

    /**
     * Every day any alert touches, in either direction. The calendar only marks a day as risky
     * or not, so direction and duration don't matter here.
     */
    fun eventDays(alerts: List<AlertWindow>, zone: TimeZone): Set<LocalDate> =
        alerts.flatMapTo(mutableSetOf()) { daysTouched(it, zone) }
}
