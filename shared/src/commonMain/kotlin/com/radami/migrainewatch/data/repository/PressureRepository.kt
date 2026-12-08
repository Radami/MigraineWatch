package com.radami.migrainewatch.data.repository

import com.radami.migrainewatch.coroutines.catchingFailures
import com.radami.migrainewatch.data.local.dao.PressureReadingDao
import com.radami.migrainewatch.data.model.PressureReading
import com.radami.migrainewatch.data.model.ReadingPlace
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.SettingsOrigin
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.data.remote.OpenMeteoApi
import com.radami.migrainewatch.data.remote.OpenMeteoArchiveApi
import com.radami.migrainewatch.data.remote.dto.OpenMeteoResponse
import com.radami.migrainewatch.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** What a fetch does with the readings already stored. */
private enum class RefreshMode {

    /** Keeps the place's stored history and replaces its forecast. Every ordinary refresh. */
    KeepHistory,

    /**
     * Replaces the place's rows outright. Used while the place's zone isn't known: rows
     * fetched before may sit on another hour grid, and would interleave with these for good.
     */
    ReplacePlace
}

/**
 * How the last fetch ended, or that one is still running.
 * Lets a screen with no readings explain why, instead of guessing.
 */
enum class RefreshState {

    /**
     * A fetch is running, or none has finished yet. Also returned when the joined
     * fetch was superseded by one for a new location that is still running.
     */
    InFlight,

    /** The series was fetched and stored. */
    Updated,

    /**
     * The fetch worked but carried no readings, so nothing was stored.
     * Distinct from [Updated] because Room delivers stored rows later, so an
     * empty table right after [Updated] can still just be a load in progress.
     */
    NoReadings,

    /** No location is set, so there was nothing to fetch for. */
    NoLocation,

    /** The fetch failed. Whatever was stored before it is untouched. */
    Failed
}

/** A fetch in progress, and the place it is writing for. */
private data class RunningFetch(val place: ReadingPlace?, val result: Deferred<RefreshState>)

/** Where a location's readings are stored. */
private fun LocationData.place(): ReadingPlace = ReadingPlace(latitude = lat, longitude = lon)

private const val TAG = "PressureRepo"

/**
 * How far back the forecast endpoint returns history on its own (`past_days=30`).
 * Anything older has to come from the archive API instead.
 */
private const val FORECAST_HISTORY_DAYS = 30L

/** How far back to reach the first time, when there is no stored history to fill a gap in. */
private const val INITIAL_BACKFILL_DAYS = 60L

/** A forecast older than this is worth refetching. Open-Meteo publishes hourly. */
private const val FORECAST_FRESHNESS_HOURS = 1L

/** Asks Open-Meteo to resolve the zone from the coordinates; the response names the result. */
private const val AUTO_TIMEZONE = "auto"

/**
 * How long readings for a place the user has left are kept. Long enough that a trip and back
 * reuses the home series; short enough that a GPS location following the user doesn't pile up
 * a place per trip forever.
 */
private const val PLACE_RETENTION_DAYS = 90L

class PressureRepository(
    private val dao: PressureReadingDao,
    private val forecastApi: OpenMeteoApi,
    private val archiveApi: OpenMeteoArchiveApi,
    private val prefs: UserPreferences,
    private val scope: CoroutineScope
) {
    // Guards [inFlight] only. The fetch itself runs outside the lock, so joining an existing
    // refresh never waits on the network — it waits on the Deferred.
    private val refreshMutex = Mutex()

    /** The refresh in progress, or null when none is. Read and replaced under [refreshMutex]. */
    private var inFlight: RunningFetch? = null

    private val _refreshState = MutableStateFlow(RefreshState.InFlight)

    /**
     * How the fetching is going, for screens that need to explain an empty series.
     * Published as a flow since refreshes are often triggered by something other
     * than the screen observing them (the hourly worker, a location change).
     */
    val refreshState: StateFlow<RefreshState> = _refreshState.asStateFlow()

    /**
     * Claims the rows stored before readings carried a place, before anything reads or writes
     * them. Every read and fetch waits on it; it never fails, so none of them can hang on it.
     */
    private val claimed: Deferred<Unit> = scope.async { claimUnassignedRows() }

    init {
        observeLocationChanges()
    }

    /**
     * The saved location's readings in [from]..[to]. Follows the location: after a move it
     * switches to the new place's rows, which may be none until its first fetch lands.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun getReadingsInRange(from: Instant, to: Instant): Flow<List<PressureReading>> =
        currentPlace().flatMapLatest { place ->
            dao.getReadingsInRange(place.latitude, place.longitude, from, to)
        }

    /**
     * The place whose readings are shown. Defaults standing in for an unreadable store are
     * skipped, so a failed read doesn't blank the screens.
     */
    private fun currentPlace(): Flow<ReadingPlace> = flow {
        claimed.await()
        emitAll(
            prefs.settings
                .filter { it.origin == SettingsOrigin.STORED }
                .map { it.location.place() }
        )
    }.distinctUntilChanged()

    /**
     * Fetches the saved location's series and stores it, or joins the fetch already running
     * for that place. Callers overlap by design, so joining avoids races between concurrent
     * fetches. Runs in [scope], not the caller's, so a closed screen can't cancel others
     * waiting on it.
     */
    suspend fun refresh(): RefreshState {
        claimed.await()

        val running = refreshMutex.withLock {
            // Read under the lock, so callers act in the order they read. Read before it, a
            // caller holding the place from before a move could cancel the new place's fetch.
            val location = readStoredLocation()

            // A fetch for another place is superseded. Its writes are harmless, since they
            // land under its own place, but its outcome must not be published over this one's.
            // An unreadable location supersedes nothing: the fetch running is still for the
            // last place known.
            val current = inFlight
            if (current != null && location != null && current.place != location.place()) {
                current.result.cancelAndJoin()
                inFlight = null
            }

            inFlight?.result?.takeIf { it.isActive }
                ?: startFetch(location).also { inFlight = RunningFetch(location?.place(), it) }
        }

        return try {
            running.await()
        } catch (e: CancellationException) {
            // The shared fetch was superseded by a new one; only rethrow if this
            // caller itself was cancelled, not because the fetch it joined was.
            currentCoroutineContext().ensureActive()
            RefreshState.InFlight
        }
    }

    /**
     * The saved location, or null when the store can't be read, whether it threw or stood in
     * defaults for it; the fetch then reports Failed, as any failure.
     */
    private suspend fun readStoredLocation(): LocationData? =
        catchingFailures { prefs.settings.first() }
            .onFailure { Logger.e(TAG, "Could not read the stored location", it) }
            .getOrNull()
            ?.takeIf { it.origin == SettingsOrigin.STORED }
            ?.location

    /**
     * Starts a fetch and publishes what becomes of it; caller records it as the one in flight.
     * Publishes [RefreshState.InFlight] before dispatching so a state read right after can't
     * see a previous fetch's stale result. A cancelled fetch publishes nothing.
     */
    private fun startFetch(location: LocationData?): Deferred<RefreshState> {
        _refreshState.value = RefreshState.InFlight
        return scope.async { fetchAndStore(location).also { _refreshState.value = it } }
    }

    /**
     * Hands the rows stored before readings carried a place to the saved location; see
     * [ReadingPlace.Unassigned]. Skipped while the store can't be read or no location is set,
     * leaving them for the next start. Logged, never thrown: every read waits on this.
     */
    private suspend fun claimUnassignedRows() {
        catchingFailures {
            val settings = prefs.settings.first()
            if (settings.origin != SettingsOrigin.STORED) return@catchingFailures

            val place = settings.location.place()
            if (place == ReadingPlace.Unassigned) return@catchingFailures

            dao.claimUnassigned(place.latitude, place.longitude)
        }.onFailure { Logger.e(TAG, "Could not claim the readings stored before places", it) }
    }

    /**
     * Fetches as soon as the saved location moves, including the first one at onboarding.
     * Only a head start: a move this doesn't see, such as one saved before this process
     * started, is still fetched by the next refresh, which always reads the saved location.
     */
    private fun observeLocationChanges() {
        scope.launch {
            prefs.settings
                // Defaults standing in for an unreadable store are not a location. Skipped
                // before the change check, so the real location coming back isn't a move.
                .filter { it.origin == SettingsOrigin.STORED }
                // The place only: a name or a newly resolved zone doesn't change which
                // readings belong to it.
                .map { it.location.place() }
                .distinctUntilChanged()
                // The location active at startup is fetched by the usual refreshes.
                .drop(1)
                // No location set: there is nothing to fetch for. Placed after drop(1) so
                // onboarding's first real location still counts.
                .filter { it != ReadingPlace.Unassigned }
                .collect { refresh() }
        }
    }

    /**
     * Runs in [scope] with no dispatcher of its own; wrapping would only hide the thread.
     * Reports failure instead of throwing: a throw here would kill the location collector,
     * silently breaking future refreshes. Cancellation still propagates; see [catchingFailures].
     */
    private suspend fun fetchAndStore(location: LocationData?): RefreshState {
        val loc = location ?: return RefreshState.Failed

        if (loc.place() == ReadingPlace.Unassigned) {
            Logger.w(TAG, "Refresh skipped: No location set")
            return RefreshState.NoLocation
        }

        // An unknown zone is requested as "auto"; storeForecast keeps the one that comes back.
        val requestZone = loc.knownZone?.id ?: AUTO_TIMEZONE
        val mode = if (loc.knownZone == null) RefreshMode.ReplacePlace else RefreshMode.KeepHistory
        val now = Clock.System.now()
        Logger.d(TAG, "Refreshing data for ${loc.name} at ${loc.lat},${loc.lon} in $requestZone")

        // Own catch, not part of the outcome: the forecast endpoint already covers 30 days,
        // so failing to backfill further just thins the chart, it isn't a refresh failure.
        if (mode == RefreshMode.KeepHistory) {
            catchingFailures { gapFillIfNeeded(loc, requestZone, now) }
                .onFailure { Logger.e(TAG, "Archive fetch failed", it) }
        }

        val outcome = catchingFailures { storeForecast(mode, loc, requestZone, now) }
            .onFailure { Logger.e(TAG, "Forecast fetch failed", it) }
            .getOrElse { RefreshState.Failed }

        // Own catch, not part of the outcome: the series is stored either way, and the next
        // refresh prunes again. Only after a store, so a place is never pruned while offline.
        if (outcome == RefreshState.Updated) {
            catchingFailures { pruneLeftPlaces(loc.place(), now) }
                .onFailure { Logger.e(TAG, "Could not prune readings for places left behind", it) }
        }

        return outcome
    }

    /** Deletes the readings of places left more than [PLACE_RETENTION_DAYS] ago. */
    private suspend fun pruneLeftPlaces(current: ReadingPlace, now: Instant) {
        dao.deletePlacesLeftBefore(
            latitude = current.latitude,
            longitude = current.longitude,
            cutoff = now - PLACE_RETENTION_DAYS.days
        )
    }

    /**
     * Fetches history older than the forecast endpoint covers, when the place has a gap. A
     * place fetched for the first time has no history at all, and gets [INITIAL_BACKFILL_DAYS].
     * Not called while the zone is unknown: the store that follows replaces the place's rows.
     */
    private suspend fun gapFillIfNeeded(loc: LocationData, requestZone: String, now: Instant) {
        val place = loc.place()
        val lastHistorical = dao.getLatestHistorical(place.latitude, place.longitude, now)
        val historyStart = now - FORECAST_HISTORY_DAYS.days
        if (lastHistorical != null && lastHistorical.dateTime >= historyStart) return

        val gapStart = lastHistorical?.dateTime ?: (now - INITIAL_BACKFILL_DAYS.days)
        // Dates only bound the request, so the fallback zone is close enough while it's unknown.
        val zone = loc.zone
        val startDate = formatDate(gapStart, zone)
        val endDate = formatDate(historyStart, zone)
        Logger.d(TAG, "Fetching archive from $startDate to $endDate")

        val response = archiveApi.getArchive(
            latitude = loc.lat,
            longitude = loc.lon,
            startDate = startDate,
            endDate = endDate,
            timezone = requestZone
        )
        val fetchedAt = Clock.System.now()
        val historical = parseResponse(response, fetchedAt).filter { it.dateTime < now }

        Logger.d(TAG, "Inserting ${historical.size} historical readings from archive")
        dao.insertHistorical(place, historical)
    }

    /** The regular fetch: past_days=30 plus the 7-day forecast, stored as one write. */
    private suspend fun storeForecast(
        mode: RefreshMode,
        loc: LocationData,
        requestZone: String,
        now: Instant
    ): RefreshState {
        Logger.d(TAG, "Fetching forecast for timezone $requestZone")
        val response = forecastApi.getForecast(
            latitude = loc.lat,
            longitude = loc.lon,
            timezone = requestZone
        )
        val fetchedAt = Clock.System.now()
        val readings = parseResponse(response, fetchedAt)

        // Not written: both write paths clear what they replace first, so an empty response
        // would wipe the forecast (or the place's whole series) instead of just updating it.
        if (readings.isEmpty()) {
            Logger.w(TAG, "Forecast response carried no readings; leaving the stored series alone")
            return RefreshState.NoReadings
        }

        val historical = readings.filter { it.dateTime < now }
        val forecast = readings.filter { it.dateTime >= now }

        Logger.d(TAG, "Inserting ${historical.size} historical and ${forecast.size} forecast readings")

        // Last chance to drop a superseded fetch before it writes; the DB writes below
        // don't suspend, so they wouldn't otherwise notice a cancellation in time.
        currentCoroutineContext().ensureActive()

        // One transaction either way: the screens observe this table, and a series briefly
        // emptied and not yet rewritten reads to them as one that never arrived.
        val place = loc.place()
        when (mode) {
            RefreshMode.KeepHistory ->
                dao.replaceSeries(place, historical = historical, forecastFrom = now, forecast = forecast)

            RefreshMode.ReplacePlace ->
                dao.replacePlace(place, historical = historical, forecast = forecast)
        }

        // A location saved without a zone takes the one Open-Meteo resolved for it. These rows
        // were requested with "auto", so they already sit on that zone's hour grid, and nothing
        // needs refetching. Own catch, as for the archive: the series is stored either way, and
        // the next refresh tries again.
        if (loc.knownZone == null && response.timezone.isNotBlank()) {
            catchingFailures { prefs.adoptTimezone(loc, response.timezone) }
                .onFailure { Logger.e(TAG, "Could not store the resolved timezone", it) }
        }

        return RefreshState.Updated
    }

    /** No dispatcher of its own: Room already runs suspending queries on its own executor. */
    suspend fun isForecastStale(): Boolean {
        claimed.await()

        val place = prefs.settings.first().location.place()
        val now = Clock.System.now()
        val fetchedAt = dao.getLatestForecastFetchTime(place.latitude, place.longitude, now) ?: return true
        return fetchedAt < now - FORECAST_FRESHNESS_HOURS.hours
    }

    /**
     * The hours [response] holds a reading for. Times arrive as instants, so no zone is needed
     * to read them and none can be applied wrongly; hours missing either pressure are dropped.
     */
    private fun parseResponse(response: OpenMeteoResponse, fetchedAt: Instant): List<PressureReading> =
        response.hourly.time.mapIndexedNotNull { i, epochSeconds ->
            val pressureMsl = response.hourly.pressureMsl.getOrNull(i) ?: return@mapIndexedNotNull null
            val surfacePressure = response.hourly.surfacePressure.getOrNull(i) ?: return@mapIndexedNotNull null
            PressureReading(Instant.fromEpochSeconds(epochSeconds), pressureMsl, surfacePressure, fetchedAt)
        }

    /** ISO `yyyy-MM-dd` in ASCII digits whatever the device locale: it goes into a query string. */
    private fun formatDate(instant: Instant, zone: TimeZone): String =
        instant.toLocalDateTime(zone).date.toString()
}
