package com.radami.migrainewatch.ui.screens.settings

import com.radami.migrainewatch.data.local.dao.NotifiedAlertDao
import com.radami.migrainewatch.data.preferences.AlertSensitivity
import com.radami.migrainewatch.data.preferences.AppSettings
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.LocationSource
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.data.repository.SymptomRepository
import com.radami.migrainewatch.domain.AlertPhase
import com.radami.migrainewatch.domain.AlertReconciler
import com.radami.migrainewatch.domain.AlertWindow
import com.radami.migrainewatch.domain.PressureAlertUseCase
import com.radami.migrainewatch.domain.PressureDirection
import com.radami.migrainewatch.domain.ReconcileResult
import com.radami.migrainewatch.notifications.NotificationPermissionState
import com.radami.migrainewatch.ui.platform.AlertDebugTools
import com.radami.migrainewatch.ui.platform.NotificationPermissions
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

/**
 * Settings shows what the user asked for next to what the system allows, and stores only the
 * former. Its debug actions drive the real alert pipeline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private companion object {
        val BERLIN = LocationData(
            source = LocationSource.GPS,
            lat = 52.52,
            lon = 13.41,
            name = "Berlin, Germany",
            timezone = "Europe/Berlin"
        )
        val FIRST_LOGGED: LocalDate = LocalDate(2026, 3, 14)
        const val ENTRIES = 12
    }

    private val settings = MutableStateFlow(
        AppSettings(alertThresholdHpa = AlertSensitivity.HIGH.thresholdHpa, location = BERLIN)
    )
    private val reconcileResults = MutableSharedFlow<ReconcileResult>()

    private val userPreferences = mockk<UserPreferences>(relaxed = true) {
        every { this@mockk.settings } returns this@SettingsViewModelTest.settings
    }
    private val symptomRepository = mockk<SymptomRepository> {
        every { getTotalCount() } returns MutableStateFlow(ENTRIES)
        coEvery { getEarliestDate() } returns FIRST_LOGGED
    }
    private val reconciler = mockk<AlertReconciler>(relaxed = true) {
        every { results } returns reconcileResults
        coEvery { reconcile(any()) } returns ReconcileResult.Success(pending = 0, cancelled = 0)
    }
    private val permissions = mockk<NotificationPermissions>(relaxed = true) {
        coEvery { currentState() } returns NotificationPermissionState.GRANTED
    }
    private val alertUseCase = mockk<PressureAlertUseCase>()
    private val notifiedAlertDao = mockk<NotifiedAlertDao>(relaxed = true)
    private val debugTools = mockk<AlertDebugTools>(relaxed = true)

    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        viewModel = SettingsViewModel(
            userPreferences, symptomRepository, reconciler, permissions, alertUseCase, notifiedAlertDao, debugTools
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** The state is shared only while the screen collects it; collecting starts at once. */
    private fun TestScope.state(): SettingsState {
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { viewModel.uiState.collect {} }
        return viewModel.uiState.value
    }

    /**
     * The debug snackbar's next line, after [action] runs. Subscribed before the action: a
     * message sent with nobody listening is dropped, as on screen.
     */
    private suspend fun TestScope.messageAfter(action: () -> Unit): String {
        val message = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) { viewModel.debugMessages.first() }

        // The messages are merged from two flows, each subscribed from a coroutine of its own.
        runCurrent()
        action()
        return message.await()
    }

    @Test
    fun `the screen shows the stored settings, the place and the log history`() = runTest {
        val state = state()

        assertEquals(AlertSensitivity.HIGH, state.alertSensitivity)
        assertEquals(BERLIN, state.location)
        assertEquals(ENTRIES, state.totalEntries)
        assertEquals(FIRST_LOGGED, state.trackingSince)
    }

    /** Wanted but blocked: the switch reads off and the warning row explains why. */
    @Test
    fun `a revoked permission shows alerts as blocked, not off`() = runTest {
        coEvery { permissions.currentState() } returns NotificationPermissionState.BLOCKED

        viewModel.refreshPermissionState()
        val state = state()

        assertTrue(state.notificationsEnabled)
        assertFalse(state.alertsDelivering)
        assertTrue(state.alertsBlocked)
    }

    /** Android asks only once; marking it first makes a denial read as blocked, not askable. */
    @Test
    fun `a finished permission request is recorded before the state is read again`() = runTest {
        viewModel.onPermissionRequestFinished()

        coVerifyOrder {
            permissions.markRequested()
            permissions.currentState()
        }
    }

    @Test
    fun `switching alerts off stores the intent only`() = runTest {
        viewModel.setNotificationsEnabled(false)

        coVerify { userPreferences.setNotificationsEnabled(false) }
        coVerify(exactly = 0) { permissions.markRequested() }
    }

    @Test
    fun `a new sensitivity is stored`() = runTest {
        viewModel.setAlertSensitivity(AlertSensitivity.LOW)

        coVerify { userPreferences.setAlertSensitivity(AlertSensitivity.LOW) }
    }

    @Test
    fun `previewing with nothing ahead says so`() = runTest {
        coEvery { alertUseCase.currentAlerts(any()) } returns emptyList()

        assertEquals("No upcoming event to preview", messageAfter { viewModel.previewNextAlert() })
    }

    /** The preview names the place, like every real warning. */
    @Test
    fun `previewing posts the next event for the saved place`() = runTest {
        val now = Clock.System.now()
        val next = AlertWindow(start = now + 2.hours, end = now + 10.hours, delta = 9f, direction = PressureDirection.DROP)
        coEvery { alertUseCase.currentAlerts(any()) } returns listOf(next)
        coEvery { debugTools.postNow(next, AlertPhase.AHEAD, TimeZone.of("Europe/Berlin"), "Berlin, Germany") } returns true

        assertEquals("Sent: 9.0 hPa drop (AHEAD)", messageAfter { viewModel.previewNextAlert() })
    }

    @Test
    fun `a blocked preview says notifications are not permitted`() = runTest {
        val now = Clock.System.now()
        val next = AlertWindow(start = now + 2.hours, end = now + 10.hours, delta = 9f, direction = PressureDirection.DROP)
        coEvery { alertUseCase.currentAlerts(any()) } returns listOf(next)
        coEvery { debugTools.postNow(any(), any(), any(), any()) } returns false

        assertEquals("Blocked — notifications are not permitted", messageAfter { viewModel.previewNextAlert() })
    }

    /** The history was hiding events; they go back in the queue at once. */
    @Test
    fun `clearing the history requeues the warnings`() = runTest {
        assertEquals("Alert history cleared", messageAfter { viewModel.clearNotificationHistory() })

        coVerifyOrder {
            notifiedAlertDao.deleteAll()
            reconciler.reconcile(any())
        }
    }

    @Test
    fun `reconciles run elsewhere show in the debug messages too`() = runTest {
        val message = messageAfter {
            backgroundScope.launch { reconcileResults.emit(ReconcileResult.Success(pending = 2, cancelled = 1)) }
        }

        assertEquals("2 pending · 1 cancelled", message)
    }
}
