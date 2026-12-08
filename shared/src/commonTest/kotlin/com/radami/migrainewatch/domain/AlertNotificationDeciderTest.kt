package com.radami.migrainewatch.domain

import com.radami.migrainewatch.data.model.ReadingPlace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class AlertNotificationDeciderTest {

    private companion object {
        /** Home in central Berlin, an office about 15 km east of it, and Zurich 670 km away. */
        val HOME = ReadingPlace(latitude = 52.52, longitude = 13.41)
        val OFFICE = ReadingPlace(latitude = 52.52, longitude = 13.63)
        val ZURICH = ReadingPlace(latitude = 47.37, longitude = 8.54)
    }

    private val now: Instant = Instant.parse("2026-07-25T12:00:00Z")

    private fun alert(
        startHoursFromNow: Long,
        durationHours: Long = 20,
        direction: PressureDirection = PressureDirection.DROP,
        delta: Float = 12f
    ) = AlertWindow(
        start = now + startHoursFromNow.hours,
        end = now + (startHoursFromNow + durationHours).hours,
        delta = delta,
        direction = direction
    )

    /** A warning for [alert], told at [place]; at home unless a test says otherwise. */
    private fun delivered(alert: AlertWindow, place: ReadingPlace? = HOME) =
        DeliveredWarning(start = alert.start, end = alert.end, direction = alert.direction, place = place)

    /** Decides for a user at [place]; at home unless a test says otherwise. */
    private fun decide(
        alerts: List<AlertWindow>,
        alreadyNotified: List<DeliveredWarning> = emptyList(),
        place: ReadingPlace? = HOME,
        notificationsEnabled: Boolean = true
    ) = AlertNotificationDecider.decide(alerts, alreadyNotified, place, notificationsEnabled, now)

    @Test
    fun `schedules a warning twelve hours before the event starts`() {
        val event = alert(startHoursFromNow = 36)

        val pending = decide(listOf(event))

        assertEquals(1, pending.size)
        assertEquals(now + 24.hours, pending[0].notifyAt)
        assertEquals(event, pending[0].alert)
    }

    @Test
    fun `warns immediately about an event found inside its own lead time`() {
        // A forecast refresh can surface an event only 3 h out; late is better than never.
        val pending = decide(listOf(alert(startHoursFromNow = 3)))

        assertEquals(1, pending.size)
        assertEquals(now, pending[0].notifyAt)
    }

    @Test
    fun `warns immediately about an event already underway`() {
        val pending = decide(listOf(alert(startHoursFromNow = -6)))

        assertEquals(1, pending.size)
        assertEquals(now, pending[0].notifyAt)
    }

    @Test
    fun `ignores events that have already finished`() {
        val pending = decide(listOf(alert(startHoursFromNow = -40, durationHours = 20)))

        assertTrue(pending.isEmpty())
    }

    @Test
    fun `does not repeat an event the user has been told about`() {
        val event = alert(startHoursFromNow = 36)

        val pending = decide(listOf(event), alreadyNotified = listOf(delivered(event)))

        assertTrue(pending.isEmpty())
    }

    @Test
    fun `treats a forecast that nudges the start as the same event`() {
        val asFirstSeen = alert(startHoursFromNow = 36)
        val asRefetched = alert(startHoursFromNow = 40)

        val pending = decide(listOf(asRefetched), alreadyNotified = listOf(delivered(asFirstSeen)))

        assertTrue(pending.isEmpty())
    }

    @Test
    fun `treats an event sharing no time with the delivered one as new`() {
        val asFirstSeen = alert(startHoursFromNow = 36, durationHours = 20)
        val afterItEnds = alert(startHoursFromNow = 57)

        val pending = decide(listOf(afterItEnds), alreadyNotified = listOf(delivered(asFirstSeen)))

        assertEquals(1, pending.size)
    }

    @Test
    fun `warns about a second event that starts soon after a short one`() {
        // The old rule matched on start times within six hours, so a brief event silenced an
        // unrelated one beginning four hours later. They share no time, so both are real.
        val brief = alert(startHoursFromNow = 36, durationHours = 2)
        val separate = alert(startHoursFromNow = 40)

        val pending = decide(listOf(separate), alreadyNotified = listOf(delivered(brief)))

        assertEquals(listOf(separate), pending.map { it.alert })
    }

    @Test
    fun `treats a forecast that stretches an event as the same event`() {
        val asFirstSeen = alert(startHoursFromNow = 36, durationHours = 20)
        val asRefetched = alert(startHoursFromNow = 34, durationHours = 30)

        val pending = decide(listOf(asRefetched), alreadyNotified = listOf(delivered(asFirstSeen)))

        assertTrue(pending.isEmpty())
    }

    @Test
    fun `a drop and a rise starting together are warned about separately`() {
        val drop = alert(startHoursFromNow = 36, direction = PressureDirection.DROP)
        val rise = alert(startHoursFromNow = 36, direction = PressureDirection.RISE)

        val pending = decide(listOf(drop, rise), alreadyNotified = listOf(delivered(drop)))

        assertEquals(listOf(rise), pending.map { it.alert })
    }

    @Test
    fun `re-announces nothing when sensitivity is raised then lowered again`() {
        // The event was notified at High. Moving to Low dropped it from the forecast's
        // qualifying set; moving back to High brings it back — but the user already knows.
        // A delivered warning keeps no threshold, so the sensitivity can't affect the match.
        val event = alert(startHoursFromNow = 36, delta = 6.5f)

        val pending = decide(listOf(event), alreadyNotified = listOf(delivered(event)))

        assertTrue(pending.isEmpty())
    }

    @Test
    fun `an event announced at home is not announced again at the office`() {
        val event = alert(startHoursFromNow = 36)

        val pending = decide(listOf(event), alreadyNotified = listOf(delivered(event, HOME)), place = OFFICE)

        assertTrue(pending.isEmpty())
    }

    @Test
    fun `an event announced in Berlin is announced again in Zurich`() {
        // Same direction, overlapping times, but other weather: Berlin's warning says nothing
        // about Zurich's drop.
        val event = alert(startHoursFromNow = 36)

        val pending = decide(listOf(event), alreadyNotified = listOf(delivered(event, HOME)), place = ZURICH)

        assertEquals(listOf(event), pending.map { it.alert })
    }

    @Test
    fun `back home the warning sent there before the trip still counts`() {
        val event = alert(startHoursFromNow = 36)
        val toldOnBothSides = listOf(delivered(event, HOME), delivered(event, ZURICH))

        val pending = decide(listOf(event), alreadyNotified = toldOnBothSides, place = HOME)

        assertTrue(pending.isEmpty())
    }

    /**
     * A GPS fix never lands on exactly the same coordinates twice. Matching is by distance,
     * so a return about 30 m from where the warning was sent still counts as home.
     */
    @Test
    fun `back home on a fix that differs slightly the warning sent there still counts`() {
        val backHome = ReadingPlace(latitude = 52.5203, longitude = 13.4102)
        assertNotEquals(HOME, backHome)

        val event = alert(startHoursFromNow = 36)
        val toldOnBothSides = listOf(delivered(event, HOME), delivered(event, ZURICH))

        val pending = decide(listOf(event), alreadyNotified = toldOnBothSides, place = backHome)

        assertTrue(pending.isEmpty())
    }

    @Test
    fun `a warning recorded before places were kept counts anywhere`() {
        val event = alert(startHoursFromNow = 36)

        val pending = decide(listOf(event), alreadyNotified = listOf(delivered(event, place = null)), place = ZURICH)

        assertTrue(pending.isEmpty())
    }

    @Test
    fun `with no known place any warning for the event counts`() {
        // Settings that can't be read say nothing about where the user is. Repeating a
        // warning is the failure a user notices, so the event alone is matched.
        val event = alert(startHoursFromNow = 36)

        val pending = decide(listOf(event), alreadyNotified = listOf(delivered(event, ZURICH)), place = null)

        assertTrue(pending.isEmpty())
    }

    @Test
    fun `schedules nothing while notifications are switched off`() {
        val pending = decide(listOf(alert(startHoursFromNow = 36)), notificationsEnabled = false)

        assertTrue(pending.isEmpty())
    }

    @Test
    fun `returns the full qualifying set so callers can cancel what is missing`() {
        val soon = alert(startHoursFromNow = 20, direction = PressureDirection.DROP)
        val later = alert(startHoursFromNow = 60, direction = PressureDirection.RISE)

        val pending = decide(listOf(later, soon))

        assertEquals(listOf(soon, later), pending.map { it.alert })
    }
}
