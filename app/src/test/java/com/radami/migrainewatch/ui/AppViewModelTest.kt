package com.radami.migrainewatch.ui

import com.radami.migrainewatch.data.location.LocationTracking
import com.radami.migrainewatch.data.location.LocationUpkeep
import com.radami.migrainewatch.data.preferences.AppSettings
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.LocationSource
import com.radami.migrainewatch.data.preferences.SettingsOrigin
import com.radami.migrainewatch.data.preferences.UserPreferences
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * The background location question is put once, to a user who chose "use my location" and
 * whom the app can't yet follow. Every other case stays quiet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {

    private companion object {
        const val BERLIN = "Berlin, Germany"

        /** Onboarded, following the device, never asked: the one case that asks. */
        val ASKS = AppSettings(
            onboardingComplete = true,
            location = LocationData(source = LocationSource.GPS, lat = 52.52, lon = 13.41, name = BERLIN),
            backgroundLocationAsked = false,
            origin = SettingsOrigin.STORED
        )
    }

    private val settings = MutableStateFlow(ASKS)
    private val tracking = MutableStateFlow(LocationTracking.WhileOpen)

    private val userPreferences = mockk<UserPreferences>(relaxed = true) {
        every { this@mockk.settings } returns this@AppViewModelTest.settings
    }
    private val upkeep = mockk<LocationUpkeep> {
        every { this@mockk.tracking } returns this@AppViewModelTest.tracking
    }

    private lateinit var viewModel: AppViewModel

    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        viewModel = AppViewModel(userPreferences, upkeep)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** The question's state is shared only while collected, as the app root does. */
    private fun TestScope.ask(): String? {
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { viewModel.backgroundLocationAsk.collect {} }
        return viewModel.backgroundLocationAsk.value
    }

    @Test
    fun `a GPS user the app can't follow is asked, naming their place`() = runTest {
        assertEquals(BERLIN, ask())
    }

    @Test
    fun `a user the app already follows is not asked`() = runTest {
        tracking.value = LocationTracking.Following

        assertNull(ask())
    }

    @Test
    fun `a user with location off is still asked`() = runTest {
        tracking.value = LocationTracking.Off

        assertEquals(BERLIN, ask())
    }

    @Test
    fun `a chosen city is not asked about`() = runTest {
        settings.value = ASKS.copy(location = ASKS.location.copy(source = LocationSource.MANUAL))

        assertNull(ask())
    }

    @Test
    fun `a user who answered is not asked again`() = runTest {
        settings.value = ASKS.copy(backgroundLocationAsked = true)

        assertNull(ask())
    }

    /** Onboarding has its own location step; the question waits until it's done. */
    @Test
    fun `a user still in onboarding is not asked`() = runTest {
        settings.value = ASKS.copy(onboardingComplete = false)

        assertNull(ask())
    }

    /** Defaults stand in for a store that can't be read; they say nothing about the user. */
    @Test
    fun `unreadable settings ask nothing`() = runTest {
        settings.value = ASKS.copy(origin = SettingsOrigin.FALLBACK)

        assertNull(ask())
    }

    @Test
    fun `the question goes away once the app can follow`() = runTest {
        assertEquals(BERLIN, ask())

        tracking.value = LocationTracking.Following

        assertNull(viewModel.backgroundLocationAsk.value)
    }

    @Test
    fun `an answer is recorded so the question isn't put again`() = runTest {
        viewModel.onBackgroundLocationAnswered()

        coVerify { userPreferences.setBackgroundLocationAsked() }
    }
}
