package com.radami.migrainewatch.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radami.migrainewatch.data.model.ReadingPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Guards against silently losing a user's history: no build type has a destructive fallback,
 * so a missing migration crashes on launch. To add one: bump [DATABASE_VERSION], build once so
 * Room exports the schema, commit it, then add a `migrate(N, N+1)` case below.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private companion object {
        const val TEST_DB = "migration-test.db"
    }

    /** Through the same driver the app uses, so migrations run exactly as they do there. */
    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = InstrumentationRegistry.getInstrumentation(),
        file = InstrumentationRegistry.getInstrumentation().targetContext.getDatabasePath(TEST_DB),
        driver = AndroidSQLiteDriver(),
        databaseClass = AppDatabase::class
    )

    /** The driver-based helper leaves its file behind, so each test starts from none. */
    @Before
    fun startFromNoDatabase() {
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(TEST_DB)
    }

    /** Pins the current schema; fails if an entity changes without bumping [DATABASE_VERSION]. */
    @Test
    fun currentSchemaIsExported() {
        helper.createDatabase(DATABASE_VERSION).close()
    }

    /**
     * SQLite requires a default (0/epoch) for the new column, but a row left there would never
     * overlap anything again and every past warning would refire. Backfill is the actual point.
     */
    @Test
    fun migration2To3_backfillsEndDateTimeFromStart() {
        val startMillis = 1_780_000_000_000L

        helper.createDatabase(2).use { connection ->
            connection.prepare(
                "INSERT INTO notified_alerts " +
                    "(startDateTime, direction, thresholdHpa, notifiedDateTime) " +
                    "VALUES (?, ?, ?, ?)"
            ).use { insert ->
                insert.bindLong(1, startMillis)
                insert.bindText(2, "drop")
                insert.bindDouble(3, 6.0)
                insert.bindLong(4, startMillis)
                insert.step()
            }
        }

        // Also validates the migrated tables against the exported v3 schema.
        helper.runMigrationsAndValidate(3, listOf(MIGRATION_2_3)).use { migrated ->
            migrated.prepare("SELECT startDateTime, endDateTime FROM notified_alerts").use { row ->
                assertTrue(row.step())
                assertEquals(startMillis, row.getLong(0))
                assertEquals(startMillis, row.getLong(1))
            }
        }
    }

    /**
     * Every stored reading must survive the table rebuild, values intact, marked unassigned so
     * the repository can claim them for the saved location. Losing them would lose history older
     * than the forecast's 30 days for good.
     */
    @Test
    fun migration3To4_keepsEveryReadingAsUnassigned() {
        val readingMillis = 1_780_000_000_000L
        val fetchedMillis = 1_780_000_360_000L
        val pressureMsl = 1013.5
        val surfacePressure = 1001.25

        helper.createDatabase(3).use { connection ->
            connection.prepare(
                "INSERT INTO pressure_readings " +
                    "(dateTime, pressureMsl, surfacePressure, fetchedDateTime) " +
                    "VALUES (?, ?, ?, ?)"
            ).use { insert ->
                insert.bindLong(1, readingMillis)
                insert.bindDouble(2, pressureMsl)
                insert.bindDouble(3, surfacePressure)
                insert.bindLong(4, fetchedMillis)
                insert.step()
            }
        }

        // Also validates the rebuilt table against the exported v4 schema, primary key included.
        helper.runMigrationsAndValidate(4, listOf(MIGRATION_3_4)).use { migrated ->
            migrated.prepare(
                "SELECT latitude, longitude, dateTime, pressureMsl, surfacePressure, fetchedDateTime " +
                    "FROM pressure_readings"
            ).use { row ->
                assertTrue(row.step())
                assertEquals(ReadingPlace.Unassigned.latitude, row.getDouble(0), 0.0)
                assertEquals(ReadingPlace.Unassigned.longitude, row.getDouble(1), 0.0)
                assertEquals(readingMillis, row.getLong(2))
                assertEquals(pressureMsl, row.getDouble(3), 0.0)
                assertEquals(surfacePressure, row.getDouble(4), 0.0)
                assertEquals(fetchedMillis, row.getLong(5))
                assertFalse("More rows than were stored", row.step())
            }
        }
    }

    /**
     * Every sent warning must survive the table rebuild, values intact, with no place. Losing
     * one would announce its event again; an unassigned row counts wherever the user is.
     */
    @Test
    fun migration3To4_keepsEverySentWarningWithoutAPlace() {
        val startMillis = 1_780_000_000_000L
        val endMillis = 1_780_072_000_000L
        val notifiedMillis = 1_779_956_800_000L
        val thresholdHpa = 6.0

        helper.createDatabase(3).use { connection ->
            connection.prepare(
                "INSERT INTO notified_alerts " +
                    "(startDateTime, endDateTime, direction, thresholdHpa, notifiedDateTime) " +
                    "VALUES (?, ?, ?, ?, ?)"
            ).use { insert ->
                insert.bindLong(1, startMillis)
                insert.bindLong(2, endMillis)
                insert.bindText(3, "drop")
                insert.bindDouble(4, thresholdHpa)
                insert.bindLong(5, notifiedMillis)
                insert.step()
            }
        }

        // Also validates the rebuilt table against the exported v4 schema, primary key included.
        helper.runMigrationsAndValidate(4, listOf(MIGRATION_3_4)).use { migrated ->
            migrated.prepare(
                "SELECT latitude, longitude, startDateTime, endDateTime, direction, thresholdHpa, notifiedDateTime " +
                    "FROM notified_alerts"
            ).use { row ->
                assertTrue(row.step())
                assertEquals(ReadingPlace.Unassigned.latitude, row.getDouble(0), 0.0)
                assertEquals(ReadingPlace.Unassigned.longitude, row.getDouble(1), 0.0)
                assertEquals(startMillis, row.getLong(2))
                assertEquals(endMillis, row.getLong(3))
                assertEquals("drop", row.getText(4))
                assertEquals(thresholdHpa, row.getDouble(5), 0.0)
                assertEquals(notifiedMillis, row.getLong(6))
                assertFalse("More rows than were stored", row.step())
            }
        }
    }
}
