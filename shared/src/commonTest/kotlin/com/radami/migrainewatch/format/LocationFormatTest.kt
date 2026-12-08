package com.radami.migrainewatch.format

import com.radami.migrainewatch.data.location.LocationTracking
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.LocationSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class LocationFormatTest {

    private companion object {
        /** Saturday 09:10 in Berlin. */
        val SET_UP: Instant = Instant.parse("2026-12-05T08:10:00Z")

        val BERLIN_GPS = LocationData(
            source = LocationSource.GPS,
            lat = 52.52,
            lon = 13.40,
            name = "Berlin, Germany",
            timezone = "Europe/Berlin",
            since = SET_UP
        )

        val ZURICH_CHOSEN = BERLIN_GPS.copy(source = LocationSource.MANUAL, name = "Zurich, Canton of Zurich, Switzerland")
    }

    @Test
    fun followingSaysSo() =
        assertEquals("From your location", formatLocationStatus(BERLIN_GPS, LocationTracking.Following))

    @Test
    fun whileOpenSaysItOnlyUpdatesOnOpen() =
        assertEquals("Updates only when you open the app", formatLocationStatus(BERLIN_GPS, LocationTracking.WhileOpen))

    @Test
    fun offSaysSo() =
        assertEquals("Location is off", formatLocationStatus(BERLIN_GPS, LocationTracking.Off))

    @Test
    fun theLastLocationChangeIsInTheLocationsZone() =
        assertEquals("Last location change Sat 5 Dec, 09:10", formatLastLocationChange(BERLIN_GPS))

    @Test
    fun aLocationSavedBeforeTimesWereKeptHasNoLastChange() =
        assertNull(formatLastLocationChange(BERLIN_GPS.copy(since = null)))

    @Test
    fun aChosenCityHasNoLastChange() =
        assertNull(formatLastLocationChange(ZURICH_CHOSEN))

    @Test
    fun aChosenCitySaysSoWhateverTheTracking() {
        LocationTracking.entries.forEach { tracking ->
            assertEquals("Chosen city", formatLocationStatus(ZURICH_CHOSEN, tracking))
        }
    }

    @Test
    fun onlyAFollowedLocationThatCantBeFollowedNeedsAttention() {
        assertFalse(LocationTracking.Following.needsAttention(BERLIN_GPS))
        assertTrue(LocationTracking.WhileOpen.needsAttention(BERLIN_GPS))
        assertTrue(LocationTracking.Off.needsAttention(BERLIN_GPS))
        assertFalse(LocationTracking.Off.needsAttention(ZURICH_CHOSEN))
    }

    @Test
    fun aWarningNamesItsPlaceBeforeItsTiming() {
        assertEquals(
            "Zurich, Switzerland · Starts Monday 21:00",
            formatWarningBody("Zurich, Switzerland", "Starts Monday 21:00")
        )
        assertEquals(
            "Current location · Starts Monday 21:00",
            formatWarningBody("Current location", "Starts Monday 21:00")
        )
    }

    @Test
    fun aPlaceIsNamedByItsCityAndCountry() {
        assertEquals(
            "Zurich, Switzerland",
            formatPlaceName(locality = "Zurich", district = "Bezirk Zürich", region = "Zürich", country = "Switzerland")
        )
    }

    /** Out of town there's no locality: the next most local part names it instead. */
    @Test
    fun aPlaceWithoutATownFallsBackToItsDistrictThenRegion() {
        assertEquals("Maloja, Switzerland", formatPlaceName(null, "Maloja", "Graubünden", "Switzerland"))
        assertEquals("Graubünden, Switzerland", formatPlaceName(null, null, "Graubünden", "Switzerland"))
    }

    @Test
    fun aPlaceWithOnlyACountryIsNamedByIt() {
        assertEquals("Switzerland", formatPlaceName(null, null, null, "Switzerland"))
    }

    /** Over open sea the geocoder knows nothing; the caller saves "Current location". */
    @Test
    fun anAnswerWithNothingInItGivesNoName() {
        assertNull(formatPlaceName(null, null, null, null))
    }
}
