package com.radami.migrainewatch.data.repository

import com.radami.migrainewatch.data.local.dao.PressureReadingDao
import com.radami.migrainewatch.data.model.PressureReading
import com.radami.migrainewatch.data.model.ReadingPlace
import com.radami.migrainewatch.data.preferences.AppSettings
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.SettingsOrigin
import com.radami.migrainewatch.data.preferences.UNKNOWN_TIMEZONE
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.data.remote.OpenMeteoApi
import com.radami.migrainewatch.data.remote.OpenMeteoArchiveApi
import com.radami.migrainewatch.data.remote.dto.HourlyData
import com.radami.migrainewatch.data.remote.dto.OpenMeteoResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.slot
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.days
import kotlin.time.toKotlinInstant
import kotlin.time.Instant as KotlinInstant

@OptIn(ExperimentalCoroutinesApi::class)
class PressureRepositoryTest {

    private companion object {
        const val BERLIN_LAT = 52.52
        const val BERLIN_LON = 13.41

        /** A searched-for city, which arrives with its zone. */
        val BERLIN = LocationData(
            source = "manual",
            lat = BERLIN_LAT,
            lon = BERLIN_LON,
            name = "Berlin",
            timezone = "Europe/Berlin"
        )

        /** The same place from GPS, which arrives without a zone. */
        val BERLIN_GPS_FIX = BERLIN.copy(source = "gps", name = "Current location", timezone = UNKNOWN_TIMEZONE)

        /** 45 min off Berlin's hourly grid, so REPLACE would collide with nothing. */
        val KATHMANDU = LocationData(
            source = "manual",
            lat = 27.71,
            lon = 85.32,
            name = "Kathmandu, Nepal",
            timezone = "Asia/Kathmandu"
        )

        /** Somewhere else again, so a second move is unmistakably a second move. */
        val REYKJAVIK = LocationData(
            source = "manual",
            lat = 64.15,
            lon = -21.94,
            name = "Reykjavik, Iceland",
            timezone = "Atlantic/Reykjavik"
        )

        /** What an unreadable store reports: the defaults, marked as standing in. */
        val FALLBACK_SETTINGS = AppSettings(origin = SettingsOrigin.FALLBACK)

        /** Enough callers that a fetch per caller would be unmistakable in the count. */
        const val OVERLAPPING_CALLERS = 5

        /** Where each city's readings are stored. */
        val BERLIN_PLACE = ReadingPlace(BERLIN_LAT, BERLIN_LON)
        val KATHMANDU_PLACE = ReadingPlace(KATHMANDU.lat, KATHMANDU.lon)

        /** Mirrors the repository's retention, which is private to it. */
        const val PLACE_RETENTION_DAYS = 90L
    }

    private val dao = mockk<PressureReadingDao>(relaxed = true)
    private val forecastApi = mockk<OpenMeteoApi>()
    private val archiveApi = mockk<OpenMeteoArchiveApi>()
    private val prefs = mockk<UserPreferences>()

    // Unconfined so a started fetch runs inline to its first suspension, letting a test say
    // "the fetch is in flight" without waiting on a clock.
    private val refreshScope = CoroutineScope(UnconfinedTestDispatcher())

    /** Mutable so a test can move the user; stubbed before construction since the watch starts then. */
    private val settings = MutableStateFlow(
        AppSettings(location = BERLIN)
    )

    private lateinit var repository: PressureRepository

    @Before
    fun setup() {
        every { prefs.settings } returns settings
        coEvery { prefs.adoptTimezone(any(), any()) } just Runs
        repository = PressureRepository(dao, forecastApi, archiveApi, prefs, refreshScope)
    }

    @After
    fun tearDown() {
        refreshScope.cancel()
    }

    /** One hour of readings, which is all any of these tests needs the API to return. */
    private fun response() = OpenMeteoResponse(
        latitude = BERLIN_LAT,
        longitude = BERLIN_LON,
        timezone = "UTC",
        hourly = HourlyData(
            time = listOf(Instant.parse("2023-10-01T12:00:00Z").epochSecond),
            pressureMsl = listOf(1013.0f),
            surfacePressure = listOf(1000.0f)
        )
    )

    /** A response that parsed to nothing: the shape a location with no series comes back in. */
    private fun emptyResponse() = response().copy(
        hourly = HourlyData(time = emptyList(), pressureMsl = emptyList(), surfacePressure = emptyList())
    )

    /** Skips the archive gap fill (triggered when stored history is over 30 days old). */
    private fun stubRecentHistory() {
        val now = Instant.now()
        coEvery { dao.getLatestHistorical(any(), any(), any()) } returns PressureReading(now.toKotlinInstant(), 1013f, 1000f, now.toKotlinInstant())
    }

    @Test
    fun `refresh fetches the forecast and saves it`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        repository.refresh()

        coVerify { forecastApi.getForecast(BERLIN_LAT, BERLIN_LON, timezone = BERLIN.timezone) }
        coVerify { dao.replaceSeries(any(), any(), any(), any()) }
    }

    /**
     * Berlin's clocks go back at 03:00 on 25 October 2026, so 02:00 local comes twice: once in
     * summer time (00:00 UTC), once in winter time (01:00 UTC). Read as instants, the two hours
     * stay two readings; read as local times they were one, and one overwrote the other.
     */
    @Test
    fun `the hour repeated when clocks go back is kept as two readings`() = runTest {
        val summerTwoAm = Instant.parse("2026-10-25T00:00:00Z")
        val winterTwoAm = Instant.parse("2026-10-25T01:00:00Z")
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response().copy(
            timezone = BERLIN.timezone,
            hourly = HourlyData(
                time = listOf(summerTwoAm.epochSecond, winterTwoAm.epochSecond),
                pressureMsl = listOf(1013f, 1012f),
                surfacePressure = listOf(1000f, 999f)
            )
        )
        stubRecentHistory()
        val stored = slot<List<PressureReading>>()
        coEvery { dao.replaceSeries(any(), capture(stored), any(), any()) } just Runs

        repository.refresh()

        assertEquals(
            listOf(summerTwoAm.toKotlinInstant(), winterTwoAm.toKotlinInstant()),
            stored.captured.map { it.dateTime }
        )
    }

    /** A location whose zone is already known keeps it; nothing is looked up or rewritten. */
    @Test
    fun `refresh keeps the zone of a location that has one`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        repository.refresh()

        coVerify(exactly = 0) { prefs.adoptTimezone(any(), any()) }
    }

    /**
     * A GPS fix carries no zone. The fetch asks Open-Meteo to resolve it from the coordinates
     * and stores the answer, so every screen can count the location's days in it.
     */
    @Test
    fun `refresh resolves and stores the zone of a location saved without one`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns
            response().copy(timezone = BERLIN.timezone)
        stubRecentHistory()

        // Its own settings, so the shared repository doesn't see a move and fetch as well.
        every { prefs.settings } returns MutableStateFlow(AppSettings(location = BERLIN_GPS_FIX))
        val gpsRepository = PressureRepository(dao, forecastApi, archiveApi, prefs, refreshScope)

        gpsRepository.refresh()

        coVerify { forecastApi.getForecast(BERLIN_LAT, BERLIN_LON, timezone = "auto") }
        coVerify { prefs.adoptTimezone(BERLIN_GPS_FIX, BERLIN.timezone) }
    }

    /** Installs from before the lookup stored "UTC" for every GPS fix; they're repaired too. */
    @Test
    fun `refresh treats the legacy UTC placeholder as an unknown zone`() = runTest {
        val legacyFix = BERLIN_GPS_FIX.copy(timezone = "UTC")
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns
            response().copy(timezone = BERLIN.timezone)
        stubRecentHistory()

        every { prefs.settings } returns MutableStateFlow(AppSettings(location = legacyFix))
        val legacyRepository = PressureRepository(dao, forecastApi, archiveApi, prefs, refreshScope)

        legacyRepository.refresh()

        coVerify { forecastApi.getForecast(BERLIN_LAT, BERLIN_LON, timezone = "auto") }
        coVerify { prefs.adoptTimezone(legacyFix, BERLIN.timezone) }
    }

    /**
     * Must replace the forecast in one transaction: a separate delete+insert lets an observer
     * see a torn series, which Today reports as a failed load. Asserted on the calls, not on
     * what an observer saw, since the tear itself is a race a behavioral test could miss.
     */
    @Test
    fun `refresh replaces the forecast atomically rather than deleting and reinserting`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        repository.refresh()

        coVerify(exactly = 1) { dao.replaceSeries(any(), any(), any(), any()) }
        coVerify(exactly = 0) { dao.deleteForecast(any(), any(), any()) }
        coVerify(exactly = 0) { dao.insertRows(any()) }
    }

    /**
     * Multiple screens/worker can call refresh at once; racing fetches could write out of
     * order. A caller arriving mid-fetch must join it, not start a competing one.
     */
    @Test
    fun `overlapping refreshes share one fetch`() = runTest {
        val fetches = AtomicInteger()

        // Held open so every caller is inside the repository at once, or the first fetch could
        // finish before the second caller even arrives.
        val releaseFetch = CompletableDeferred<Unit>()
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } coAnswers {
            fetches.incrementAndGet()
            releaseFetch.await()
            response()
        }
        stubRecentHistory()

        // Uses the test scope's own async, not backgroundScope, so advanceUntilIdle drives it.
        val callers = List(OVERLAPPING_CALLERS) { async { repository.refresh() } }
        advanceUntilIdle()

        releaseFetch.complete(Unit)
        callers.awaitAll()

        assertEquals(1, fetches.get())
        coVerify(exactly = 1) { dao.replaceSeries(any(), any(), any(), any()) }
    }

    /** A finished refresh is not one to join: the next caller starts a fetch of its own. */
    @Test
    fun `a refresh after the previous one finished fetches again`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        repository.refresh()
        repository.refresh()

        coVerify(exactly = 2) { forecastApi.getForecast(any(), any(), timezone = any()) }
    }

    /** Stored readings belong to a place, so the repository itself notices a move and refetches. */
    @Test
    fun `moving refetches for the new location`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        settings.value = AppSettings(location = KATHMANDU)
        advanceUntilIdle()

        coVerify {
            forecastApi.getForecast(KATHMANDU.lat, KATHMANDU.lon, timezone = KATHMANDU.timezone)
        }
    }

    /**
     * Readings belong to their place, so a move writes the new place's series beside the old
     * one. Berlin and Kathmandu grids never agree, but they no longer share a key to collide on.
     */
    @Test
    fun `moving stores the new place's series beside the old one`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        settings.value = AppSettings(location = KATHMANDU)
        advanceUntilIdle()

        coVerify(exactly = 1) { dao.replaceSeries(KATHMANDU_PLACE, any(), any(), any()) }
        coVerify(exactly = 0) { dao.deletePlace(BERLIN_LAT, BERLIN_LON) }
    }

    /**
     * Issue #17. A move saved while no repository was watching, such as by a background wake
     * in a fresh process, is where the app starts. The watch never sees it change, so the next
     * refresh has to fetch for it on its own, and store under it.
     */
    @Test
    fun `a move saved before the repository started is fetched for the new place`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        every { prefs.settings } returns MutableStateFlow(AppSettings(location = KATHMANDU))
        val freshProcessRepository = PressureRepository(dao, forecastApi, archiveApi, prefs, refreshScope)

        freshProcessRepository.refresh()

        coVerify { forecastApi.getForecast(KATHMANDU.lat, KATHMANDU.lon, timezone = KATHMANDU.timezone) }
        coVerify(exactly = 1) { dao.replaceSeries(KATHMANDU_PLACE, any(), any(), any()) }
    }

    /** Screens see the saved place's readings, and switch to the new place's on a move. */
    @Test
    fun `readings follow the saved place`() = runTest {
        val now = Instant.now().toKotlinInstant()
        val berlinReadings = listOf(PressureReading(now, 1013f, 1000f, now))
        every { dao.getReadingsInRange(BERLIN_LAT, BERLIN_LON, any(), any()) } returns flowOf(berlinReadings)
        every { dao.getReadingsInRange(KATHMANDU.lat, KATHMANDU.lon, any(), any()) } returns flowOf(emptyList())

        val readings = repository.getReadingsInRange(now, now)
        assertEquals(berlinReadings, readings.first())

        settings.value = AppSettings(location = KATHMANDU)
        assertEquals(emptyList<PressureReading>(), readings.first())
    }

    /**
     * Rows stored before readings carried a place all belong to the location saved then, since
     * a move used to delete every row. They're handed to it on first start, so no history is lost.
     */
    @Test
    fun `rows stored before places are claimed for the saved location`() = runTest {
        coVerify(exactly = 1) { dao.claimUnassigned(BERLIN_LAT, BERLIN_LON) }
    }

    /** Defaults standing in for an unreadable store aren't the saved location; claim nothing. */
    @Test
    fun `rows stored before places are not claimed while settings can't be read`() = runTest {
        every { prefs.settings } returns MutableStateFlow(FALLBACK_SETTINGS)
        PressureRepository(dao, forecastApi, archiveApi, prefs, refreshScope)

        // The one claim is the shared repository's, built in setup with Berlin readable.
        coVerify(exactly = 1) { dao.claimUnassigned(any(), any()) }
    }

    /** A place left more than 90 days ago is deleted after each stored fetch; the current one never is. */
    @Test
    fun `a stored fetch prunes places left more than 90 days ago`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()
        val cutoff = slot<KotlinInstant>()
        coEvery { dao.deletePlacesLeftBefore(BERLIN_LAT, BERLIN_LON, capture(cutoff)) } just Runs

        // The repository reads the clock itself, so the cutoff falls between these two readings.
        val before = Instant.now().toKotlinInstant()
        repository.refresh()
        val after = Instant.now().toKotlinInstant()

        val retention = PLACE_RETENTION_DAYS.days
        assertTrue(cutoff.captured in (before - retention)..(after - retention))
    }

    /** Offline, nothing is pruned: a failed fetch says nothing about which places are left. */
    @Test
    fun `a failed fetch prunes nothing`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } throws IOException("offline")
        stubRecentHistory()

        repository.refresh()

        coVerify(exactly = 0) { dao.deletePlacesLeftBefore(any(), any(), any()) }
    }

    /**
     * A GPS fix arrives without a zone. Rows fetched before the zone was known may sit on
     * another hour grid, so the place's rows are replaced rather than overwritten by hour.
     */
    @Test
    fun `a location without a known zone replaces its place's rows`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns
            response().copy(timezone = BERLIN.timezone)

        every { prefs.settings } returns MutableStateFlow(AppSettings(location = BERLIN_GPS_FIX))
        val gpsRepository = PressureRepository(dao, forecastApi, archiveApi, prefs, refreshScope)

        gpsRepository.refresh()

        coVerify(exactly = 1) { dao.replacePlace(BERLIN_PLACE, any(), any()) }
        coVerify(exactly = 0) { dao.replaceSeries(any(), any(), any(), any()) }
    }

    /** Where the data already is. Refetching for it on every start would be a fetch for nothing. */
    @Test
    fun `the location in force at startup is not treated as a move`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        advanceUntilIdle()

        coVerify(exactly = 0) { forecastApi.getForecast(any(), any(), timezone = any()) }
    }

    /** The name is just a label, not part of what was fetched; a rename describes the same readings. */
    @Test
    fun `renaming a location without moving it does not refetch`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        settings.value = AppSettings(location = BERLIN.copy(name = "Berlin, State of Berlin, Germany"))
        advanceUntilIdle()

        coVerify(exactly = 0) { forecastApi.getForecast(any(), any(), timezone = any()) }
    }

    /**
     * A store that can't be read reports the defaults (no location) rather than throwing.
     * Read as a move, a disk error would wrongly send a fetch for a nonexistent place.
     */
    @Test
    fun `settings falling back to no location is not treated as a move`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        repository.refresh()
        assertEquals(RefreshState.Updated, repository.refreshState.value)

        settings.value = FALLBACK_SETTINGS
        advanceUntilIdle()

        // If acted on, this would cancel any in-flight fetch and settle on NoLocation, making
        // the card ask for a location that's actually set fine.
        assertEquals(RefreshState.Updated, repository.refreshState.value)
    }

    /** And the watch is still watching once the store can be read again. */
    @Test
    fun `a move after a failed settings read is still noticed`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        settings.value = FALLBACK_SETTINGS
        advanceUntilIdle()

        settings.value = AppSettings(location = KATHMANDU)
        advanceUntilIdle()

        coVerify {
            forecastApi.getForecast(KATHMANDU.lat, KATHMANDU.lon, timezone = KATHMANDU.timezone)
        }
    }

    /**
     * The store recovering hands back the location it had all along. Read as a move, it would
     * replace the whole series and lose the archive history older than 30 days for good.
     */
    @Test
    fun `settings recovering from a failed read is not treated as a move`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        settings.value = FALLBACK_SETTINGS
        advanceUntilIdle()
        settings.value = AppSettings(location = BERLIN)
        advanceUntilIdle()

        coVerify(exactly = 0) { forecastApi.getForecast(any(), any(), timezone = any()) }
    }

    /** Same, when the very first read at startup is the one that failed. */
    @Test
    fun `settings recovering from a failed read at startup is not treated as a move`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        settings.value = FALLBACK_SETTINGS
        PressureRepository(dao, forecastApi, archiveApi, prefs, refreshScope)
        advanceUntilIdle()

        settings.value = AppSettings(location = BERLIN)
        advanceUntilIdle()

        coVerify(exactly = 0) { forecastApi.getForecast(any(), any(), timezone = any()) }
    }

    @Test
    fun `refresh skips when no location is set`() = runTest {
        settings.value = AppSettings(location = LocationData(lat = 0.0, lon = 0.0))

        // Reported as its own outcome, not as a failure: there is nothing wrong with the app
        // or the network, and the card that shows this must not blame either.
        assertEquals(RefreshState.NoLocation, repository.refresh())
        coVerify(exactly = 0) { forecastApi.getForecast(any(), any(), timezone = any()) }
    }

    /** Defaults standing in for an unreadable store aren't "no location": the app failed. */
    @Test
    fun `refresh while settings can't be read reports a failure`() = runTest {
        settings.value = FALLBACK_SETTINGS

        assertEquals(RefreshState.Failed, repository.refresh())
        coVerify(exactly = 0) { forecastApi.getForecast(any(), any(), timezone = any()) }
    }

    /** Nor are they a move: the fetch running is still for the last place known, so it's joined. */
    @Test
    fun `refresh while settings can't be read joins the fetch already running`() = runTest {
        val releaseFetch = CompletableDeferred<Unit>()
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } coAnswers {
            releaseFetch.await()
            response()
        }
        stubRecentHistory()

        val first = async { repository.refresh() }
        advanceUntilIdle()

        settings.value = FALLBACK_SETTINGS
        val second = async { repository.refresh() }
        advanceUntilIdle()

        releaseFetch.complete(Unit)

        assertEquals(RefreshState.Updated, first.await())
        assertEquals(RefreshState.Updated, second.await())
        coVerify(exactly = 1) { dao.replaceSeries(any(), any(), any(), any()) }
    }

    /**
     * A network failure must come back as a value, not a throw: thrown, it would reach the
     * worker (reported as false success), a ViewModel init (crash), or kill the location
     * collector permanently.
     */
    @Test
    fun `a failed fetch is reported rather than thrown`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } throws IOException("offline")
        stubRecentHistory()

        assertEquals(RefreshState.Failed, repository.refresh())
        assertEquals(RefreshState.Failed, repository.refreshState.value)
    }

    /** And leaves the stored series alone, so a stale forecast survives a failed refresh. */
    @Test
    fun `a failed fetch writes nothing`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } throws IOException("offline")
        stubRecentHistory()

        repository.refresh()

        coVerify(exactly = 0) { dao.replaceSeries(any(), any(), any(), any()) }
        coVerify(exactly = 0) { dao.replacePlace(any(), any(), any()) }
    }

    /**
     * The state a screen watches has to move when the fetching does, not only when it ends: a
     * card reading it in the middle of a fetch would otherwise be told about the fetch before.
     */
    @Test
    fun `a refresh reports itself in flight before settling on its outcome`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        stubRecentHistory()

        repository.refresh()
        assertEquals(RefreshState.Updated, repository.refreshState.value)

        // Held open so the second refresh can be caught while it is still out.
        val releaseFetch = CompletableDeferred<Unit>()
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } coAnswers {
            releaseFetch.await()
            response()
        }

        val second = async { repository.refresh() }
        advanceUntilIdle()
        assertEquals(RefreshState.InFlight, repository.refreshState.value)

        releaseFetch.complete(Unit)
        second.await()
        assertEquals(RefreshState.Updated, repository.refreshState.value)
    }

    /**
     * An empty response must be reported, not stored: replaceSeries still deletes the old
     * forecast even when it has nothing to insert, so storing this would erase good data.
     */
    @Test
    fun `a response with no readings is reported and not written`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns emptyResponse()
        stubRecentHistory()

        assertEquals(RefreshState.NoReadings, repository.refresh())

        coVerify(exactly = 0) { dao.replaceSeries(any(), any(), any(), any()) }
        coVerify(exactly = 0) { dao.deleteForecast(any(), any(), any()) }
    }

    /** And a move with nothing to move to deletes nothing, for the old place or the new one. */
    @Test
    fun `a move whose response is empty deletes nothing`() = runTest {
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns emptyResponse()
        stubRecentHistory()

        settings.value = AppSettings(location = KATHMANDU)
        advanceUntilIdle()

        coVerify(exactly = 0) { dao.deletePlace(any(), any()) }
        coVerify(exactly = 0) { dao.replacePlace(any(), any(), any()) }
        coVerify(exactly = 0) { dao.deleteForecast(any(), any(), any()) }
    }

    /**
     * This DAO call used to sit outside every catch, so a Room failure here threw out of the
     * fetch entirely. Refresh still succeeds: this call is only for the archive gap fill.
     */
    @Test
    fun `a storage failure on the way to the network is not thrown out of refresh`() = runTest {
        coEvery { dao.getLatestHistorical(any(), any(), any()) } throws IllegalStateException("database closed")
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()

        assertEquals(RefreshState.Updated, repository.refresh())
        coVerify(exactly = 1) { dao.replaceSeries(any(), any(), any(), any()) }
    }

    /**
     * The location collector must keep watching after a failed fetch. A throw reaching it would
     * end it silently, and the app would quietly stop noticing moves until restarted.
     */
    @Test
    fun `a move whose fetch fails does not stop the next move being noticed`() = runTest {
        stubRecentHistory()
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } throws IOException("offline")

        settings.value = AppSettings(location = KATHMANDU)
        advanceUntilIdle()

        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()
        settings.value = AppSettings(location = REYKJAVIK)
        advanceUntilIdle()

        coVerify {
            forecastApi.getForecast(REYKJAVIK.lat, REYKJAVIK.lon, timezone = REYKJAVIK.timezone)
        }
    }

    /**
     * Room's write can't be interrupted mid-transaction, so a fetch superseded by a move may
     * still finish writing. It must land under the old place, never the new one. [NonCancellable]
     * simulates that uninterruptible write.
     */
    @Test
    fun `a fetch superseded by a move writes under its own place`() = runTest {
        stubRecentHistory()
        coEvery { forecastApi.getForecast(any(), any(), timezone = any()) } returns response()

        val berlinWriteReached = CompletableDeferred<Unit>()
        val releaseBerlinWrite = CompletableDeferred<Unit>()
        val writes = Collections.synchronizedList(mutableListOf<ReadingPlace>())

        coEvery { dao.replaceSeries(BERLIN_PLACE, any(), any(), any()) } coAnswers {
            withContext(NonCancellable) {
                berlinWriteReached.complete(Unit)
                releaseBerlinWrite.await()
                writes.add(BERLIN_PLACE)
            }
        }
        coEvery { dao.replaceSeries(KATHMANDU_PLACE, any(), any(), any()) } coAnswers { writes.add(KATHMANDU_PLACE) }

        val ordinary = async { repository.refresh() }
        berlinWriteReached.await()

        // Cancels the Berlin fetch mid-write; the collector suspends waiting for it to finish.
        settings.value = AppSettings(location = KATHMANDU)

        releaseBerlinWrite.complete(Unit)
        ordinary.await()
        advanceUntilIdle()

        assertEquals(listOf(BERLIN_PLACE, KATHMANDU_PLACE), writes.toList())
    }
}
