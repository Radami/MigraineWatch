package com.radami.migrainewatch.domain

import com.radami.migrainewatch.data.location.DevicePosition
import com.radami.migrainewatch.data.location.distanceMeters
import com.radami.migrainewatch.data.model.ReadingPlace
import kotlin.time.Instant

/**
 * How far apart two places can be and still share their weather, so an event announced at one
 * counts as announced at the other. Pressure changes come with weather systems hundreds of
 * kilometres across: a commute or a day out stays well inside, Berlin to Zurich (670 km) doesn't.
 */
const val SAME_WEATHER_METERS = 150_000.0

/**
 * A warning the user has already been sent: the event's window and direction, which is what
 * deduplication matches on, and where the user was told. Not an [AlertWindow], since a delivered
 * warning keeps no delta, and deliberately without the threshold it was sent at, so a
 * sensitivity change can't make an already announced event look new.
 */
data class DeliveredWarning(
    override val start: Instant,
    override val end: Instant,
    override val direction: PressureDirection,
    /** Where the user was told, or null for a warning recorded before places were kept. */
    val place: ReadingPlace?
) : PressureSpan

/**
 * Whether this warning already told someone now at [place] about [event]: the same event,
 * announced within [SAME_WEATHER_METERS] of there.
 *
 * A place unknown on either side, a warning recorded before places were kept or settings that
 * can't be read, gives nothing to measure. The event alone is matched then, as it was before
 * warnings carried a place: a repeated warning is what the user notices.
 */
fun DeliveredWarning.covers(event: PressureSpan, place: ReadingPlace?): Boolean {
    if (!isSameEventAs(event)) return false

    val toldAt = this.place ?: return true
    val now = place ?: return true

    return distanceMeters(toldAt.toPosition(), now.toPosition()) < SAME_WEATHER_METERS
}

private fun ReadingPlace.toPosition() = DevicePosition(latitude = latitude, longitude = longitude)
