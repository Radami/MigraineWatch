package com.radami.migrainewatch.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import com.radami.migrainewatch.domain.DeliveredWarning
import com.radami.migrainewatch.domain.PressureDirection
import kotlin.time.Instant

/**
 * A pressure event the user has already been notified about, and where they were told.
 * Kept so a repeating hourly forecast only gets announced once; matched to a forecast by
 * overlap of the whole window and by distance, see AlertNotificationDecider.
 *
 * The place is part of the key: the same event announced at two places far apart is two
 * warnings, and recording the second must not overwrite the first.
 */
@Entity(
    tableName = "notified_alerts",
    primaryKeys = ["latitude", "longitude", "startDateTime", "direction"]
)
data class NotifiedAlert(
    /** Where the user was told: the saved location then. [ReadingPlace.Unassigned] if unknown. */
    val latitude: Double,
    val longitude: Double,
    val startDateTime: Instant,
    /** Default matches MIGRATION_2_3's column default; every insert supplies a real value. */
    @ColumnInfo(defaultValue = "0")
    val endDateTime: Instant,
    /** A `PressureDirection.wireName`; read back via `ofWireName`, not trusted as a constant name. */
    val direction: String,
    /** The sensitivity in force when it was sent. Diagnostic only — see the decider. */
    val thresholdHpa: Float,
    val notifiedDateTime: Instant
)

/** The place the user was told at, or null when it isn't known. */
private fun NotifiedAlert.placeOrNull(): ReadingPlace? =
    ReadingPlace(latitude, longitude).takeIf { it != ReadingPlace.Unassigned }

/**
 * The warning this row records, or null when its direction is one this build can't read.
 * Such a row then matches no event: re-announcing is safer than silencing the wrong one.
 */
fun NotifiedAlert.toDeliveredWarning(): DeliveredWarning? {
    val direction = PressureDirection.ofWireName(direction) ?: return null

    return DeliveredWarning(
        start = startDateTime,
        end = endDateTime,
        direction = direction,
        place = placeOrNull()
    )
}
