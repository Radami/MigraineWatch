package com.radami.migrainewatch.ui.screens.onboarding

import com.radami.migrainewatch.data.location.DevicePosition
import com.radami.migrainewatch.data.location.PlaceNamer
import com.radami.migrainewatch.data.preferences.CURRENT_LOCATION_NAME
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.LocationSource
import com.radami.migrainewatch.data.preferences.UNKNOWN_TIMEZONE
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.data.remote.GeocodingApi
import com.radami.migrainewatch.data.remote.dto.GeocodingResponse
import com.radami.migrainewatch.data.remote.dto.GeocodingResult
import com.radami.migrainewatch.notifications.NotificationPermissionState
import com.radami.migrainewatch.ui.platform.NotificationPermissions
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The city search sends a query only once typing pauses, and only the latest query's answer is
 * shown: replies arrive out of order, and an older, slower one must not replace newer results.
 * Whatever the user picks is saved with when it was picked, and a device position by its name.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

    private companion object {
        val ZURICH = GeocodingResult(name = "Zurich", latitude = 47.37, longitude = 8.54, country = "Switzerland")
        val ZUG = GeocodingResult(name = "Zug", latitude = 47.17, longitude = 8.52, country = "Switzerland")

        val ZURICH_WITH_ZONE = ZURICH.copy(timezone = "Europe/Zurich")
        val BERLIN_FIX = DevicePosition(52.52, 13.41)
        const val BERLIN_NAME = "Berlin, Germany"
        val PICKED_AT: Instant = Instant.parse("2026-12-06T09:10:00Z")

        /** Long enough that the newer query's reply lands well before this one's. */
        const val SLOW_REPLY_MILLIS = 5_000L
    }

    private val geocodingApi = mockk<GeocodingApi>()
    private val userPreferences = mockk<UserPreferences>(relaxed = true)
    private val permissions = mockk<NotificationPermissions>(relaxed = true) {
        coEvery { currentState() } returns NotificationPermissionState.GRANTED
    }
    private val placeNamer = mockk<PlaceNamer>()
    private val clock = object : Clock {
        override fun now(): Instant = PICKED_AT
    }
    private val testDispatcher = StandardTestDispatcher()

    private lateinit var viewModel: OnboardingViewModel

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        coEvery { geocodingApi.search("Zurich", any(), any(), any()) } returns GeocodingResponse(listOf(ZURICH))

        viewModel = OnboardingViewModel(geocodingApi, userPreferences, permissions, placeNamer, clock)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `fast typing sends only the query typing paused on`() = runTest {
        viewModel.updateSearchQuery("Zu")
        advanceTimeBy(OnboardingViewModel.SEARCH_DEBOUNCE_MILLIS / 2)
        viewModel.updateSearchQuery("Zurich")
        advanceUntilIdle()

        coVerify(exactly = 0) { geocodingApi.search("Zu", any(), any(), any()) }
        assertEquals(listOf(ZURICH), viewModel.uiState.value.searchResults)
    }

    @Test
    fun `a slower reply to an older query does not replace newer results`() = runTest {
        coEvery { geocodingApi.search("Zu", any(), any(), any()) } coAnswers {
            delay(SLOW_REPLY_MILLIS)
            GeocodingResponse(listOf(ZUG))
        }

        // "Zu" has been sent and is still waiting on its reply when "Zurich" is typed.
        viewModel.updateSearchQuery("Zu")
        advanceTimeBy(OnboardingViewModel.SEARCH_DEBOUNCE_MILLIS + 1)
        runCurrent()
        viewModel.updateSearchQuery("Zurich")
        advanceUntilIdle()

        assertEquals(listOf(ZURICH), viewModel.uiState.value.searchResults)
        assertFalse(viewModel.uiState.value.isSearching)
    }

    @Test
    fun `clearing the query back to one letter stops the search`() = runTest {
        viewModel.updateSearchQuery("Zurich")
        viewModel.updateSearchQuery("Z")
        advanceUntilIdle()

        coVerify(exactly = 0) { geocodingApi.search(any(), any(), any(), any()) }
        assertEquals(emptyList<GeocodingResult>(), viewModel.uiState.value.searchResults)
        assertFalse(viewModel.uiState.value.isSearching)
    }

    /** The location the save wrote, for checking field by field. */
    private fun savedLocation(): LocationData {
        val saved = slot<LocationData>()
        coVerify { userPreferences.saveLocation(capture(saved)) }
        return saved.captured
    }

    @Test
    fun `the device's position is saved under the geocoder's name, stamped with now`() = runTest {
        coEvery { placeNamer.nameOf(BERLIN_FIX) } returns BERLIN_NAME

        viewModel.saveGpsLocation(BERLIN_FIX)
        advanceUntilIdle()

        assertEquals(
            LocationData(
                source = LocationSource.GPS,
                lat = BERLIN_FIX.latitude,
                lon = BERLIN_FIX.longitude,
                name = BERLIN_NAME,
                timezone = UNKNOWN_TIMEZONE,
                since = PICKED_AT
            ),
            savedLocation()
        )
        coVerify { userPreferences.setOnboardingComplete(true) }
        assertTrue(viewModel.uiState.value.savedSuccessfully)
    }

    /** Coordinates mean nothing to a user: a plain name stands in until the next move. */
    @Test
    fun `a position the geocoder can't name is saved as Current location`() = runTest {
        coEvery { placeNamer.nameOf(BERLIN_FIX) } returns null

        viewModel.saveGpsLocation(BERLIN_FIX)
        advanceUntilIdle()

        assertEquals(CURRENT_LOCATION_NAME, savedLocation().name)
    }

    @Test
    fun `a failed lookup still saves the position`() = runTest {
        coEvery { placeNamer.nameOf(BERLIN_FIX) } throws IllegalStateException("geocoder down")

        viewModel.saveGpsLocation(BERLIN_FIX)
        advanceUntilIdle()

        assertEquals(CURRENT_LOCATION_NAME, savedLocation().name)
        assertTrue(viewModel.uiState.value.savedSuccessfully)
    }

    @Test
    fun `a picked city is saved as chosen, in its own zone`() = runTest {
        viewModel.selectCity(ZURICH_WITH_ZONE)
        advanceUntilIdle()

        assertEquals(
            LocationData(
                source = LocationSource.MANUAL,
                lat = ZURICH.latitude,
                lon = ZURICH.longitude,
                name = "Zurich, Switzerland",
                timezone = "Europe/Zurich",
                since = PICKED_AT
            ),
            savedLocation()
        )
    }

    /** Alerts default on, and nothing later would ask, so onboarding ends on the question. */
    @Test
    fun `finishing asks for notifications while the system still can`() = runTest {
        coEvery { permissions.currentState() } returns NotificationPermissionState.REQUESTABLE

        viewModel.selectCity(ZURICH_WITH_ZONE)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.requestNotificationPermission)
        assertFalse(viewModel.uiState.value.savedSuccessfully)
    }

    @Test
    fun `a failed save stays on onboarding with the error`() = runTest {
        coEvery { userPreferences.saveLocation(any()) } throws IllegalStateException("disk full")

        viewModel.selectCity(ZURICH_WITH_ZONE)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.savedSuccessfully)
        assertFalse(viewModel.uiState.value.isSaving)
        assertEquals("disk full", viewModel.uiState.value.error)
    }
}
