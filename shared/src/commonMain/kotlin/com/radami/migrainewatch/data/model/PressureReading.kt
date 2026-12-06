package com.radami.migrainewatch.data.model

import androidx.room.Entity
import com.radami.migrainewatch.domain.PressureSample
import kotlin.time.Instant

/** One hour of pressure at the current place, as everything outside the data layer sees it. */
data class PressureReading(
    val dateTime: Instant,
    val pressureMsl: Float,
    val surfacePressure: Float,
    val fetchedDateTime: Instant
)

/** What detection needs from a stored reading. */
fun PressureReading.toPressureSample(): PressureSample =
    PressureSample(dateTime, pressureMsl)

/**
 * The coordinates a series was fetched for. Compared exactly: a place is the saved location's
 * own coordinates, not anything near them.
 */
data class ReadingPlace(val latitude: Double, val longitude: Double) {
    companion object {
        /**
         * Rows stored before readings carried a place. They all belong to the location saved at
         * the time, since a location change used to delete every row, and are claimed for it on
         * first start. Never a real place: (0, 0) is how the app spells "no location set".
         */
        val Unassigned = ReadingPlace(latitude = 0.0, longitude = 0.0)
    }
}

/**
 * A reading as stored: the hour, plus the place it was fetched for. Readings for several places
 * live side by side, so a location change only switches which place is read; it deletes nothing.
 */
@Entity(
    tableName = "pressure_readings",
    primaryKeys = ["latitude", "longitude", "dateTime"]
)
data class PressureReadingRow(
    val latitude: Double,
    val longitude: Double,
    val dateTime: Instant,
    val pressureMsl: Float,
    val surfacePressure: Float,
    val fetchedDateTime: Instant
)

fun PressureReading.toRow(place: ReadingPlace): PressureReadingRow =
    PressureReadingRow(
        latitude = place.latitude,
        longitude = place.longitude,
        dateTime = dateTime,
        pressureMsl = pressureMsl,
        surfacePressure = surfacePressure,
        fetchedDateTime = fetchedDateTime
    )
