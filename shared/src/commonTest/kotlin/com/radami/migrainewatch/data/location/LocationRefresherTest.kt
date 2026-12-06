package com.radami.migrainewatch.data.location

import com.radami.migrainewatch.data.preferences.CURRENT_LOCATION_NAME
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.LocationSource
import com.radami.migrainewatch.data.preferences.UNKNOWN_TIMEZONE
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.testing.InMemoryDataStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LocationRefresherTest {

    private val preferences = UserPreferences(InMemoryDataStore())
    private val namer = FakePlaceNamer()
    private val clock = FixedClock(Trip.LANDED)
    private val refresher = LocationRefresher(preferences, namer, clock)

    private suspend fun saved(): LocationData = preferences.settings.first().location

    @Test
    fun aMoveToZurichIsSavedNamedAndStamped() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)

        assertEquals(LocationCheck.Moved, refresher.onFix(Trip.ZURICH))

        assertEquals(
            LocationData(
                source = LocationSource.GPS,
                lat = Trip.ZURICH.latitude,
                lon = Trip.ZURICH.longitude,
                name = "Zurich, Switzerland",
                timezone = UNKNOWN_TIMEZONE,
                since = Trip.LANDED
            ),
            saved()
        )
    }

    @Test
    fun aFixUnder10KmWritesNothingAndNamesNothing() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)

        assertEquals(LocationCheck.Unchanged, refresher.onFix(DevicePosition(52.48, 13.33)))

        assertEquals(Trip.BERLIN_GPS, saved())
        assertTrue(namer.asked.isEmpty())
    }

    @Test
    fun aChosenCityStaysPut() = runTest {
        preferences.saveLocation(Trip.ZURICH_CHOSEN)

        assertEquals(LocationCheck.NotGps, refresher.onFix(Trip.BERLIN))

        assertEquals(Trip.ZURICH_CHOSEN, saved())
    }

    @Test
    fun aFailedLookupStillSavesTheMoveAsCurrentLocation() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)
        namer.name = null

        assertEquals(LocationCheck.Moved, refresher.onFix(Trip.ZURICH))

        assertEquals(CURRENT_LOCATION_NAME, saved().name)
        assertEquals(Trip.ZURICH.latitude, saved().lat)
    }

    /** The user picks a city while the new place is being named: their choice wins. */
    @Test
    fun aCityPickedDuringTheLookupIsNotOverwritten() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)
        val pickingCity = object : PlaceNamer {
            override suspend fun nameOf(position: DevicePosition): String {
                preferences.saveLocation(Trip.ZURICH_CHOSEN)
                return "Zurich, Switzerland"
            }
        }

        val check = LocationRefresher(preferences, pickingCity, clock).onFix(Trip.ZURICH)

        assertEquals(LocationCheck.NotGps, check)
        assertEquals(Trip.ZURICH_CHOSEN, saved())
    }

    /** A background wake and an app open bring the same move: it is saved, and fetched, once. */
    @Test
    fun theSameMoveArrivingTwiceAtOnceIsSavedOnce() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)
        namer.takesTime = true

        val results = listOf(
            async { refresher.onFix(Trip.ZURICH) },
            async { refresher.onFix(Trip.ZURICH) }
        ).awaitAll()

        assertEquals(listOf(LocationCheck.Moved, LocationCheck.Unchanged), results)
        assertEquals(1, namer.asked.size)
    }
}
