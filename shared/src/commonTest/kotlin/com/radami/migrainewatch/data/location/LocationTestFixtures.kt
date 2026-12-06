package com.radami.migrainewatch.data.location

import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.LocationSource
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.yield

/** The proposal's running example: set up in Berlin on Saturday, in Zurich by Tuesday. */
internal object Trip {
    val BERLIN = DevicePosition(52.52, 13.40)
    val ZURICH = DevicePosition(47.37, 8.54)

    /** Saturday 09:10 in Berlin. */
    val SET_UP: Instant = Instant.parse("2026-12-05T08:10:00Z")

    /** Tuesday 11:38 in Zurich. */
    val LANDED: Instant = Instant.parse("2026-12-08T10:38:00Z")

    val BERLIN_GPS = LocationData(
        source = LocationSource.GPS,
        lat = BERLIN.latitude,
        lon = BERLIN.longitude,
        name = "Berlin, Germany",
        timezone = "Europe/Berlin",
        since = SET_UP
    )

    val ZURICH_CHOSEN = LocationData(
        source = LocationSource.MANUAL,
        lat = ZURICH.latitude,
        lon = ZURICH.longitude,
        name = "Zurich, Canton of Zurich, Switzerland",
        timezone = "Europe/Zurich",
        since = SET_UP
    )
}

internal class FixedClock(var now: Instant) : Clock {
    override fun now(): Instant = now
}

internal class FakePlaceNamer(var name: String? = "Zurich, Switzerland") : PlaceNamer {
    val asked = mutableListOf<DevicePosition>()

    /** Suspends each lookup, like a real geocoder, so two fixes can overlap. */
    var takesTime = false

    override suspend fun nameOf(position: DevicePosition): String? {
        asked += position
        if (takesTime) yield()
        return name
    }
}
