package com.radami.migrainewatch.data.local

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.radami.migrainewatch.data.local.dao.PressureReadingDao
import com.radami.migrainewatch.data.model.PressureReading
import com.radami.migrainewatch.data.model.ReadingPlace
import com.radami.migrainewatch.data.model.toRow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@RunWith(AndroidJUnit4::class)
class PressureReadingDaoTest {

    private companion object {
        /** A short run of hourly readings — enough to have a grid, small enough to read. */
        const val SERIES_HOURS = 6

        val BERLIN = ReadingPlace(latitude = 52.52, longitude = 13.41)
        val KATHMANDU = ReadingPlace(latitude = 27.71, longitude = 85.32)

        /** How long ago a left place was last fetched, either side of a 90-day cutoff. */
        const val LEFT_LONG_AGO_DAYS = 120
        const val LEFT_RECENTLY_DAYS = 10
        const val CUTOFF_DAYS = 90
    }

    private lateinit var db: AppDatabase
    private lateinit var dao: PressureReadingDao

    @Before
    fun createDb() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setDriver(AndroidSQLiteDriver())
            .build()
        dao = db.pressureReadingDao()
    }

    @After
    fun closeDb() {
        db.close()
    }

    @Test
    fun insertAndGetReadings() = runBlocking {
        val now = Instant.fromEpochSeconds(Clock.System.now().epochSeconds)
        val readings = listOf(
            PressureReading(now, 1013f, 1000f, now),
            PressureReading(now + 1.hours, 1014f, 1001f, now)
        )

        dao.insertHistorical(BERLIN, readings)

        val result = dao.getReadingsInRange(BERLIN.latitude, BERLIN.longitude, now - 1.seconds, now + 3601.seconds).first()
        assertEquals(2, result.size)
        assertEquals(1013f, result[0].pressureMsl)
    }

    @Test
    fun deleteForecastOnlyDeletesFutureData() = runBlocking {
        val now = Instant.fromEpochSeconds(Clock.System.now().epochSeconds)
        val pastReading = PressureReading(now - 1.hours, 1010f, 1000f, now)
        val futureReading = PressureReading(now + 1.hours, 1020f, 1010f, now)

        dao.insertHistorical(BERLIN, listOf(pastReading, futureReading))

        dao.deleteForecast(BERLIN.latitude, BERLIN.longitude, now)

        val allReadings = dao.getAllReadings(BERLIN.latitude, BERLIN.longitude).first()
        assertEquals(1, allReadings.size)
        assertEquals(1010f, allReadings[0].pressureMsl)
    }

    /**
     * Two places' readings sit side by side. Berlin and Kathmandu grids are 45 minutes apart, so
     * without the place in the key they would interleave into one bogus series; with it, each
     * place reads back only its own.
     */
    @Test
    fun eachPlaceReadsBackOnlyItsOwnReadings() = runBlocking {
        val noonUtc = Instant.parse("2026-09-06T10:00:00Z")

        // Berlin: midday local lands on the hour in UTC.
        val berlin = (0 until SERIES_HOURS).map { hour ->
            PressureReading(noonUtc + hour.hours, 1013f, 1000f, noonUtc)
        }

        // Kathmandu: the same wall-clock hours, 45 minutes off Berlin's grid.
        val kathmandu = (0 until SERIES_HOURS).map { hour ->
            PressureReading(noonUtc + hour.hours - 45.minutes, 1005f, 995f, noonUtc)
        }

        dao.insertHistorical(BERLIN, berlin)
        dao.insertHistorical(KATHMANDU, kathmandu)

        assertEquals(berlin, dao.getAllReadings(BERLIN.latitude, BERLIN.longitude).first())
        assertEquals(kathmandu, dao.getAllReadings(KATHMANDU.latitude, KATHMANDU.longitude).first())
    }

    /** A forecast refresh for one place leaves every other place's forecast alone. */
    @Test
    fun replaceSeriesTouchesOnlyItsOwnPlace() = runBlocking {
        val now = Instant.fromEpochSeconds(Clock.System.now().epochSeconds)
        val forecast = listOf(PressureReading(now + 1.hours, 1020f, 1010f, now))
        dao.insertHistorical(BERLIN, forecast)
        dao.insertHistorical(KATHMANDU, forecast)

        dao.replaceSeries(KATHMANDU, historical = emptyList(), forecastFrom = now, forecast = emptyList())

        assertEquals(forecast, dao.getAllReadings(BERLIN.latitude, BERLIN.longitude).first())
        assertTrue(dao.getAllReadings(KATHMANDU.latitude, KATHMANDU.longitude).first().isEmpty())
    }

    /** Replacing a place clears every row of that place, even ones on another hour grid. */
    @Test
    fun replacePlaceClearsRowsTheNewSeriesCannotOverwrite() = runBlocking {
        val noonUtc = Instant.parse("2026-09-06T10:00:00Z")
        val onTheHour = PressureReading(noonUtc, 1013f, 1000f, noonUtc)
        val offTheHour = PressureReading(noonUtc - 45.minutes, 1005f, 995f, noonUtc)
        dao.insertHistorical(KATHMANDU, listOf(onTheHour))
        dao.insertHistorical(BERLIN, listOf(onTheHour))

        dao.replacePlace(KATHMANDU, historical = listOf(offTheHour), forecast = emptyList())

        assertEquals(listOf(offTheHour), dao.getAllReadings(KATHMANDU.latitude, KATHMANDU.longitude).first())
        assertEquals(listOf(onTheHour), dao.getAllReadings(BERLIN.latitude, BERLIN.longitude).first())
    }

    /** Rows stored before places carried one are handed to the saved location, and only those. */
    @Test
    fun claimUnassignedMovesOnlyUnassignedRows() = runBlocking {
        val noonUtc = Instant.parse("2026-09-06T10:00:00Z")
        val legacy = PressureReading(noonUtc, 1013f, 1000f, noonUtc)
        val kathmandu = PressureReading(noonUtc + 1.hours, 1005f, 995f, noonUtc)
        dao.insertHistorical(ReadingPlace.Unassigned, listOf(legacy))
        dao.insertHistorical(KATHMANDU, listOf(kathmandu))

        dao.claimUnassigned(BERLIN.latitude, BERLIN.longitude)

        assertEquals(
            listOf(legacy.toRow(BERLIN), kathmandu.toRow(KATHMANDU)),
            dao.getAllRows().sortedBy { it.dateTime }
        )
    }

    /**
     * A claim skipped once, while settings couldn't be read, leaves the saved place fetched
     * since with rows for the same hours. Its own fresher row wins; the old one is left
     * unassigned, and the pruning of places left long ago removes it in time.
     */
    @Test
    fun claimUnassignedKeepsThePlacesOwnRowForAnHourBothHave() = runBlocking {
        val noonUtc = Instant.parse("2026-09-06T10:00:00Z")
        val legacy = PressureReading(noonUtc, 1013f, 1000f, noonUtc)
        val fetchedSince = PressureReading(noonUtc, 1009f, 996f, noonUtc + 1.days)
        dao.insertHistorical(ReadingPlace.Unassigned, listOf(legacy))
        dao.insertHistorical(BERLIN, listOf(fetchedSince))

        dao.claimUnassigned(BERLIN.latitude, BERLIN.longitude)

        assertEquals(
            setOf(legacy.toRow(ReadingPlace.Unassigned), fetchedSince.toRow(BERLIN)),
            dao.getAllRows().toSet()
        )
    }

    /**
     * A place whose newest fetch is older than the cutoff is deleted, whole. One fetched more
     * recently stays whole, its old rows too, and so does the current place, however old its rows.
     */
    @Test
    fun deletePlacesLeftBeforeKeepsRecentAndCurrentPlaces() = runBlocking {
        val now = Instant.fromEpochSeconds(Clock.System.now().epochSeconds)
        val leftLongAgo = now - LEFT_LONG_AGO_DAYS.days
        val leftRecently = now - LEFT_RECENTLY_DAYS.days
        val reykjavik = ReadingPlace(latitude = 64.15, longitude = -21.94)

        dao.insertHistorical(KATHMANDU, listOf(PressureReading(leftLongAgo, 1005f, 995f, leftLongAgo)))
        dao.insertHistorical(
            reykjavik,
            listOf(
                PressureReading(leftLongAgo, 995f, 985f, leftLongAgo),
                PressureReading(leftRecently, 990f, 980f, leftRecently)
            )
        )
        dao.insertHistorical(BERLIN, listOf(PressureReading(leftLongAgo, 1013f, 1000f, leftLongAgo)))

        dao.deletePlacesLeftBefore(BERLIN.latitude, BERLIN.longitude, cutoff = now - CUTOFF_DAYS.days)

        val rowsLeft = dao.getAllRows().groupingBy { ReadingPlace(it.latitude, it.longitude) }.eachCount()
        assertEquals(mapOf(BERLIN to 1, reykjavik to 2), rowsLeft)
    }
}
