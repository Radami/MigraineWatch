package com.radami.migrainewatch.data.local

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.radami.migrainewatch.data.model.ReadingPlace

/**
 * Adds `notified_alerts.endDateTime` so a warning records the whole event window, not
 * just its start. Old start-only matching with a tolerance could conflate separate events.
 */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(connection: SQLiteConnection) {
        // Default 0 here must match @ColumnInfo(defaultValue) on the entity, or Room
        // rejects the migrated schema.
        connection.execSQL(
            "ALTER TABLE notified_alerts ADD COLUMN endDateTime INTEGER NOT NULL DEFAULT 0"
        )

        // Existing rows have no end date. Collapse the window onto the start rather than
        // leaving the epoch default, which would make every past warning re-fire once.
        connection.execSQL("UPDATE notified_alerts SET endDateTime = startDateTime")
    }
}

/**
 * Gives every reading the place it was fetched for, so a location change no longer has to delete
 * them. The place joins the primary key, which SQLite can't change in place: the table is
 * rebuilt, and existing rows are copied over as [ReadingPlace.Unassigned]. The repository claims
 * them for the saved location on first start; a migration can't read the settings.
 */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(connection: SQLiteConnection) {
        // Must match the schema Room exports for PressureReadingRow, column order included.
        connection.execSQL(
            """
            CREATE TABLE `pressure_readings_new` (
                `latitude` REAL NOT NULL,
                `longitude` REAL NOT NULL,
                `dateTime` INTEGER NOT NULL,
                `pressureMsl` REAL NOT NULL,
                `surfacePressure` REAL NOT NULL,
                `fetchedDateTime` INTEGER NOT NULL,
                PRIMARY KEY(`latitude`, `longitude`, `dateTime`)
            )
            """.trimIndent()
        )

        // (0, 0) is ReadingPlace.Unassigned.
        connection.execSQL(
            """
            INSERT INTO `pressure_readings_new`
                (latitude, longitude, dateTime, pressureMsl, surfacePressure, fetchedDateTime)
            SELECT 0, 0, dateTime, pressureMsl, surfacePressure, fetchedDateTime
            FROM `pressure_readings`
            """.trimIndent()
        )

        connection.execSQL("DROP TABLE `pressure_readings`")
        connection.execSQL("ALTER TABLE `pressure_readings_new` RENAME TO `pressure_readings`")
    }
}
