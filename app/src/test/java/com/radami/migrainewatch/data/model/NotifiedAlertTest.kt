package com.radami.migrainewatch.data.model

import com.radami.migrainewatch.domain.DeliveredWarning
import com.radami.migrainewatch.domain.PressureDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.time.Instant

class NotifiedAlertTest {

    private companion object {
        val START: Instant = Instant.parse("2026-07-25T12:00:00Z")
        val END: Instant = Instant.parse("2026-07-26T08:00:00Z")
        val BERLIN = ReadingPlace(latitude = 52.52, longitude = 13.41)
    }

    private fun row(direction: String, place: ReadingPlace = BERLIN) = NotifiedAlert(
        latitude = place.latitude,
        longitude = place.longitude,
        startDateTime = START,
        endDateTime = END,
        direction = direction,
        thresholdHpa = 6f,
        notifiedDateTime = START
    )

    @Test
    fun `a stored warning becomes the window direction and place it announced`() {
        assertEquals(
            DeliveredWarning(
                start = START,
                end = END,
                direction = PressureDirection.RISE,
                place = BERLIN
            ),
            row(PressureDirection.RISE.wireName).toDeliveredWarning()
        )
    }

    /** Rows migrated from before warnings carried a place hold (0, 0), which is no place. */
    @Test
    fun `a stored warning from before places were kept has no place`() {
        assertNull(requireNotNull(row(PressureDirection.RISE.wireName, ReadingPlace.Unassigned).toDeliveredWarning()).place)
    }

    /** Rows outlive the build that wrote them; a direction this build can't read matches nothing. */
    @Test
    fun `a stored warning with an unreadable direction is dropped`() {
        assertNull(row("sideways").toDeliveredWarning())
    }
}
