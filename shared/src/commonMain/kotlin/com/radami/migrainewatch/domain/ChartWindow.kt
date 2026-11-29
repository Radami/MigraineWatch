package com.radami.migrainewatch.domain

import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

private const val SECONDS_PER_HOUR = 3600L

/** Daily points sit at local noon, so a day's label lands in the middle of its own data. */
private const val DAILY_ANCHOR_HOUR = 12

/** How much time one chart point covers; also fixes how far the chart reaches overall. */
enum class ChartStep(val hours: Int) {
    ThreeHours(3),
    SixHours(6),
    OneDay(24);

    val seconds: Long get() = hours * SECONDS_PER_HOUR
}

/**
 * The span the pressure chart draws, and the single definition of where a moment lands on it.
 * Anchored on "now" snapped to the step: three steps of history, four ahead. Lives in the
 * domain, not the composable, so callers like the ViewModel can use the same math.
 */
data class ChartWindow(
    val anchorEpochSecond: Long,
    val step: ChartStep
) {
    companion object {
        /** Chart index of the anchor point: the snapped "now". */
        const val ANCHOR_INDEX = 3

        /** Every drawn point, from three steps back to four steps ahead of the anchor. */
        val POINT_INDICES = 0..7

        /**
         * The window around [now], pinned in [zone] for every step. Sub-day steps floor to the
         * step's local hour boundary (00:00, 03:00, … for three hours), so points land on round
         * local hours, where the location's hourly readings are. The daily step snaps to local
         * noon so the "now" line stays near the current day's label.
         */
        fun around(
            now: Instant,
            step: ChartStep,
            zone: TimeZone
        ): ChartWindow {
            val local = now.toLocalDateTime(zone)

            val anchorHour = when (step) {
                ChartStep.OneDay -> DAILY_ANCHOR_HOUR
                else -> local.hour / step.hours * step.hours
            }

            // A floored hour skipped by a DST change resolves to the first moment after the
            // gap, which is still no later than now.
            val anchor = local.date.atTime(anchorHour, 0).toInstant(zone).epochSeconds

            return ChartWindow(anchorEpochSecond = anchor, step = step)
        }
    }

    /**
     * How far the plot area reaches past the first/last point. The daily step draws segmented
     * cells with the point centred, so it needs a half-step margin; hourly steps don't.
     */
    private val edgeMarginSeconds: Long = when (step) {
        ChartStep.OneDay -> step.seconds / 2
        else -> 0L
    }

    /**
     * The instant point [index] is sampled at, in exact multiples of the step. A daily window
     * crossing DST can drift later points an hour off local noon, but never onto another date.
     */
    fun epochSecondAt(index: Int): Long =
        anchorEpochSecond + (index - ANCHOR_INDEX) * step.seconds

    /**
     * [instant] as a chart x-value, fractional between points. Values outside
     * [POINT_INDICES] are still returned; drawing clips them to the plot area.
     */
    fun xOf(instant: Instant): Float =
        ANCHOR_INDEX + (instant.epochSeconds - anchorEpochSecond).toFloat() / step.seconds

    /**
     * The instant chart x-value [x] falls on: the inverse of [xOf], defined between points too.
     * Needed for the strip of plot past the last point.
     */
    fun instantAt(x: Float): Instant =
        Instant.fromEpochSeconds(anchorEpochSecond + ((x - ANCHOR_INDEX) * step.seconds).toLong())

    /** Left edge of the plot area. */
    val firstVisible: Instant =
        Instant.fromEpochSeconds(epochSecondAt(POINT_INDICES.first) - edgeMarginSeconds)

    /** Right edge of the plot area. */
    val lastVisible: Instant =
        Instant.fromEpochSeconds(epochSecondAt(POINT_INDICES.last) + edgeMarginSeconds)

    /** Whether any part of [alert] falls inside the plot area (merely touching an edge doesn't count). */
    fun covers(alert: AlertWindow): Boolean =
        alert.end > firstVisible && alert.start < lastVisible
}
