package com.radami.migrainewatch.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.radami.migrainewatch.data.model.PressureReading
import com.radami.migrainewatch.data.model.PressureReadingRow
import com.radami.migrainewatch.data.model.ReadingPlace
import com.radami.migrainewatch.data.model.toRow
import kotlinx.coroutines.flow.Flow
import kotlin.time.Instant

/** The columns a [PressureReading] is read from: a row without its place. */
private const val READING_COLUMNS = "dateTime, pressureMsl, surfacePressure, fetchedDateTime"

/** Every query below is for one place; this is how each one picks it. */
private const val AT_PLACE = "latitude = :latitude AND longitude = :longitude"

/**
 * Every read and write names the place it is for. Readings for other places stay in the table
 * untouched, so a fetch that finishes after a move can't leak into the new place's series.
 */
@Dao
interface PressureReadingDao {

    // REPLACE so a refresh rewrites every hour it fetched, keeping the stored series from
    // a single fetch. IGNORE let stale rows from earlier runs survive and mix with fresh data.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRows(rows: List<PressureReadingRow>)

    suspend fun insertHistorical(place: ReadingPlace, readings: List<PressureReading>) =
        insertRows(readings.map { it.toRow(place) })

    @Query("DELETE FROM pressure_readings WHERE $AT_PLACE AND dateTime >= :from")
    suspend fun deleteForecast(latitude: Double, longitude: Double, from: Instant)

    @Query("DELETE FROM pressure_readings WHERE $AT_PLACE")
    suspend fun deletePlace(latitude: Double, longitude: Double)

    /**
     * Writes one fetch's whole series at once: history, then forecast from [forecastFrom] on.
     * One transaction because [getReadingsInRange] is observed live; split into separate
     * calls, a reader could catch the series with its forecast deleted but not yet reinserted.
     */
    @Transaction
    suspend fun replaceSeries(
        place: ReadingPlace,
        historical: List<PressureReading>,
        forecastFrom: Instant,
        forecast: List<PressureReading>
    ) {
        insertHistorical(place, historical)
        deleteForecast(place.latitude, place.longitude, forecastFrom)
        insertRows(forecast.map { it.toRow(place) })
    }

    /**
     * Replaces [place]'s rows outright, history included. [replaceSeries] overwrites by hour,
     * which only works when old and new rows share an hour grid; rows fetched before the
     * place's zone was known may not (Kathmandu is 45 minutes off any whole-hour grid).
     */
    @Transaction
    suspend fun replacePlace(
        place: ReadingPlace,
        historical: List<PressureReading>,
        forecast: List<PressureReading>
    ) {
        deletePlace(place.latitude, place.longitude)
        insertRows((historical + forecast).map { it.toRow(place) })
    }

    /**
     * Hands the rows stored before readings carried a place to [place]. See [ReadingPlace.Unassigned].
     * An hour the place already has keeps its own, fresher row; the old one stays unassigned
     * until [deletePlacesLeftBefore] prunes it, rather than failing the claim on every start.
     */
    @Query("UPDATE OR IGNORE pressure_readings SET latitude = :latitude, longitude = :longitude WHERE latitude = 0 AND longitude = 0")
    suspend fun claimUnassigned(latitude: Double, longitude: Double)

    /**
     * Deletes every place other than the current one whose newest fetch is older than [cutoff].
     * A place is fetched hourly while it's current, so its newest fetch is when the user left it.
     * Each place's newest fetch is found in one grouped pass, rather than once per row.
     */
    @Query(
        """
        DELETE FROM pressure_readings
        WHERE (latitude, longitude) IN (
            SELECT latitude, longitude FROM pressure_readings
            WHERE NOT ($AT_PLACE)
            GROUP BY latitude, longitude
            HAVING MAX(fetchedDateTime) < :cutoff
        )
        """
    )
    suspend fun deletePlacesLeftBefore(latitude: Double, longitude: Double, cutoff: Instant)

    @Query("SELECT $READING_COLUMNS FROM pressure_readings WHERE $AT_PLACE AND dateTime BETWEEN :from AND :to ORDER BY dateTime ASC")
    fun getReadingsInRange(latitude: Double, longitude: Double, from: Instant, to: Instant): Flow<List<PressureReading>>

    @Query("SELECT $READING_COLUMNS FROM pressure_readings WHERE $AT_PLACE AND dateTime < :now ORDER BY dateTime DESC LIMIT 1")
    suspend fun getLatestHistorical(latitude: Double, longitude: Double, now: Instant): PressureReading?

    @Query("SELECT fetchedDateTime FROM pressure_readings WHERE $AT_PLACE AND dateTime >= :now ORDER BY dateTime ASC LIMIT 1")
    suspend fun getLatestForecastFetchTime(latitude: Double, longitude: Double, now: Instant): Instant?

    @Query("SELECT $READING_COLUMNS FROM pressure_readings WHERE $AT_PLACE ORDER BY dateTime ASC")
    fun getAllReadings(latitude: Double, longitude: Double): Flow<List<PressureReading>>

    /** Every row, place included; for tests of what is stored where. */
    @Query("SELECT * FROM pressure_readings ORDER BY latitude, longitude, dateTime")
    suspend fun getAllRows(): List<PressureReadingRow>
}
