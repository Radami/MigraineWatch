package com.radami.migrainewatch.domain

import com.radami.migrainewatch.data.local.dao.NotifiedAlertDao
import com.radami.migrainewatch.data.location.DevicePosition
import com.radami.migrainewatch.data.location.MIN_MOVE_METERS
import com.radami.migrainewatch.data.location.distanceMeters
import com.radami.migrainewatch.data.model.NotifiedAlert
import com.radami.migrainewatch.data.model.ReadingPlace
import com.radami.migrainewatch.data.preferences.AppSettings
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.LocationSource
import com.radami.migrainewatch.data.preferences.SettingsOrigin
import com.radami.migrainewatch.data.preferences.UserPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Pins the reconcile algorithm against a fake queue, apart from any platform: what it asks a
 * queue to hold and drop, and what it reports back.
 */
class AlertReconcilerTest {

    private companion object {
        val NOW: Instant = Instant.parse("2026-08-23T12:00:00Z")

        val EVENT_START: Instant = Instant.parse("2026-08-25T00:00:00Z")
        val EVENT_END: Instant = Instant.parse("2026-08-25T20:00:00Z")

        const val EVENT_NAME = "alert_notification_drop_496560"

        val BERLIN = ReadingPlace(latitude = 52.52, longitude = 13.41)
        val ZURICH = ReadingPlace(latitude = 47.37, longitude = 8.54)

        /** A commute: home in central Berlin, the office about 15 km east of it. */
        val HOME = BERLIN
        val OFFICE = ReadingPlace(latitude = 52.52, longitude = 13.63)

        /** Settings saved at [location], picked as [source] says. */
        fun settingsAt(location: ReadingPlace, source: String = LocationSource.MANUAL) = AppSettings(
            location = LocationData(source = source, lat = location.latitude, lon = location.longitude)
        )
    }

    private class FakeQueue : AlertWarningQueue {
        val pending = linkedMapOf<String, PendingAlertNotification>()
        val cancelled = mutableListOf<String>()

        override suspend fun pendingNames(): Set<String> = pending.keys.toSet()

        override suspend fun cancel(name: String) {
            cancelled += name
            pending.remove(name)
        }

        override suspend fun schedule(name: String, notification: PendingAlertNotification, now: Instant) {
            pending[name] = notification
        }

        /** A notification as a previous run would have queued it. */
        fun pendingFor(alert: AlertWindow) =
            PendingAlertNotification(alert = alert, notifyAt = NOW, phase = AlertPhase.AHEAD)
    }

    private val alert = AlertWindow(
        start = EVENT_START,
        end = EVENT_END,
        delta = 9f,
        direction = PressureDirection.DROP
    )

    private val alertUseCase = mockk<PressureAlertUseCase>()
    private val notifiedAlertDao = mockk<NotifiedAlertDao>(relaxed = true)
    private val userPreferences = mockk<UserPreferences>()
    private val queue = FakeQueue()

    private lateinit var reconciler: AlertReconciler

    @Before
    fun setup() {
        every { userPreferences.settings } returns flowOf(AppSettings())
        coEvery { alertUseCase.currentAlerts(any()) } returns listOf(alert)
        coEvery { notifiedAlertDao.getNotifiedSince(any()) } returns emptyList()

        reconciler = AlertReconciler(queue, alertUseCase, notifiedAlertDao, userPreferences)
    }

    private fun reconcile(): ReconcileResult = runBlocking { reconciler.reconcile(NOW) }

    @Test
    fun `a qualifying event is queued under its event name`() {
        assertEquals(ReconcileResult.Success(pending = 1, cancelled = 0), reconcile())

        assertEquals(listOf(EVENT_NAME), queue.pending.keys.toList())
        assertEquals(alert, queue.pending.getValue(EVENT_NAME).alert)
        assertEquals(Instant.parse("2026-08-24T12:00:00Z"), queue.pending.getValue(EVENT_NAME).notifyAt)
    }

    @Test
    fun `the name is the same for a forecast that drifts within the hour`() {
        reconcile()
        val drifted = alert.copy(start = EVENT_START + 20.minutes)
        coEvery { alertUseCase.currentAlerts(any()) } returns listOf(drifted)

        assertEquals(ReconcileResult.Success(pending = 1, cancelled = 0), reconcile())

        assertEquals(listOf(EVENT_NAME), queue.pending.keys.toList())
        assertEquals(drifted, queue.pending.getValue(EVENT_NAME).alert)
        assertTrue(queue.cancelled.isEmpty())
    }

    @Test
    fun `a queued warning whose event left the forecast is cancelled`() {
        reconcile()
        coEvery { alertUseCase.currentAlerts(any()) } returns emptyList()

        assertEquals(ReconcileResult.Success(pending = 0, cancelled = 1), reconcile())

        assertEquals(listOf(EVENT_NAME), queue.cancelled)
        assertTrue(queue.pending.isEmpty())
    }

    @Test
    fun `a warning that still qualifies is not cancelled`() {
        reconcile()
        reconcile()

        assertTrue(queue.cancelled.isEmpty())
        assertEquals(listOf(EVENT_NAME), queue.pending.keys.toList())
    }

    @Test
    fun `nothing is queued while notifications are switched off`() {
        every { userPreferences.settings } returns flowOf(AppSettings(notificationsEnabled = false))

        assertEquals(ReconcileResult.Success(pending = 0, cancelled = 0), reconcile())

        assertTrue(queue.pending.isEmpty())
    }

    @Test
    fun `switching notifications off cancels what was queued`() {
        reconcile()
        every { userPreferences.settings } returns flowOf(AppSettings(notificationsEnabled = false))

        assertEquals(ReconcileResult.Success(pending = 0, cancelled = 1), reconcile())

        assertTrue(queue.pending.isEmpty())
    }

    @Test
    fun `a failure is reported as a value and leaves the queue alone`() {
        reconcile()
        val boom = IllegalStateException("db unavailable")
        coEvery { alertUseCase.currentAlerts(any()) } throws boom

        assertEquals(ReconcileResult.Failed(boom), reconcile())

        assertEquals(listOf(EVENT_NAME), queue.pending.keys.toList())
        assertTrue(queue.cancelled.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `every reconcile is published on results`() = runTest(UnconfinedTestDispatcher()) {
        val seen = mutableListOf<ReconcileResult>()
        val collector = launch { reconciler.results.collect { seen += it } }

        reconciler.reconcile(NOW)
        coEvery { alertUseCase.currentAlerts(any()) } returns emptyList()
        reconciler.reconcile(NOW)
        collector.cancel()

        assertEquals(
            listOf(
                ReconcileResult.Success(pending = 1, cancelled = 0),
                ReconcileResult.Success(pending = 0, cancelled = 1)
            ),
            seen
        )
    }

    @Test
    fun `an event already delivered is not queued again`() {
        coEvery { notifiedAlertDao.getNotifiedSince(any()) } returns
            listOf(notifiedAt(Instant.parse("2026-08-23T11:00:00Z")))

        assertEquals(ReconcileResult.Success(pending = 0, cancelled = 0), reconcile())

        assertTrue(queue.pending.isEmpty())
    }

    @Test
    fun `a warning recorded ahead of its time still counts as pending, not delivered`() {
        coEvery { notifiedAlertDao.getNotifiedSince(any()) } returns
            listOf(notifiedAt(Instant.parse("2026-08-24T12:00:00Z")))

        assertEquals(ReconcileResult.Success(pending = 1, cancelled = 0), reconcile())

        assertEquals(listOf(EVENT_NAME), queue.pending.keys.toList())
    }

    @Test
    fun `a warning recorded for exactly now counts as delivered`() {
        coEvery { notifiedAlertDao.getNotifiedSince(any()) } returns listOf(notifiedAt(NOW))

        assertEquals(ReconcileResult.Success(pending = 0, cancelled = 0), reconcile())
    }

    @Test
    fun `old delivered warnings are pruned after a successful reconcile`() {
        reconcile()

        coVerify(exactly = 1) { notifiedAlertDao.deleteOlderThan(Instant.parse("2026-07-24T12:00:00Z")) }
    }

    /**
     * A 15 km commute counts as a move, yet home and office share the same weather. The drop
     * announced at home is the same drop at the office, so it must not be announced again.
     */
    @Test
    fun `a commute does not announce again an event already announced at home`() {
        // The premise: by the app's own rule, the commute is a move.
        val commute = distanceMeters(HOME.toPosition(), OFFICE.toPosition())
        assertTrue("commute is $commute m", commute >= MIN_MOVE_METERS)

        // Announced at home on Sunday 11:00; the GPS location has since followed the user to work.
        coEvery { notifiedAlertDao.getNotifiedSince(any()) } returns
            listOf(notifiedAt(Instant.parse("2026-08-23T11:00:00Z"), toldAt = HOME))
        every { userPreferences.settings } returns flowOf(settingsAt(OFFICE, LocationSource.GPS))

        assertEquals(ReconcileResult.Success(pending = 0, cancelled = 0), reconcile())

        assertTrue(queue.pending.isEmpty())
    }

    /**
     * Same direction, overlapping times, but other weather: a Berlin warning says nothing about
     * Zurich's drop. Nothing is cleared to get there; Berlin's record simply doesn't count here.
     */
    @Test
    fun `an event announced in Berlin is announced again in Zurich without clearing anything`() {
        coEvery { notifiedAlertDao.getNotifiedSince(any()) } returns
            listOf(notifiedAt(Instant.parse("2026-08-23T11:00:00Z"), toldAt = BERLIN))
        every { userPreferences.settings } returns flowOf(settingsAt(ZURICH))

        assertEquals(ReconcileResult.Success(pending = 1, cancelled = 0), reconcile())

        assertEquals(listOf(EVENT_NAME), queue.pending.keys.toList())
        coVerify(exactly = 0) { notifiedAlertDao.deleteAll() }
    }

    /** They say nothing about where the user is, and repeating a warning is what a user notices. */
    @Test
    fun `unreadable settings never announce an event twice`() {
        coEvery { notifiedAlertDao.getNotifiedSince(any()) } returns
            listOf(notifiedAt(Instant.parse("2026-08-23T11:00:00Z"), toldAt = ZURICH))
        every { userPreferences.settings } returns flowOf(
            settingsAt(BERLIN).copy(origin = SettingsOrigin.FALLBACK)
        )

        assertEquals(ReconcileResult.Success(pending = 0, cancelled = 0), reconcile())
    }

    /**
     * Callers overlap: a fetch landing, a settings change, the background refresh. Two runs at
     * once could interleave their reads and writes of the queue, so the second waits its turn.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `overlapping reconciles run one at a time`() = runTest {
        val firstInside = CompletableDeferred<Unit>()
        var inside = 0
        var mostInside = 0
        val gatedQueue = object : AlertWarningQueue {
            override suspend fun pendingNames(): Set<String> {
                inside++
                mostInside = maxOf(mostInside, inside)
                firstInside.await()
                inside--
                return emptySet()
            }

            override suspend fun cancel(name: String) = Unit

            override suspend fun schedule(name: String, notification: PendingAlertNotification, now: Instant) = Unit
        }
        val gatedReconciler = AlertReconciler(gatedQueue, alertUseCase, notifiedAlertDao, userPreferences)

        val first = launch { gatedReconciler.reconcile(NOW) }
        val second = launch { gatedReconciler.reconcile(NOW) }
        runCurrent()
        firstInside.complete(Unit)
        joinAll(first, second)

        assertEquals(1, mostInside)
    }

    /**
     * A caller that goes away (a closed screen, an expired background task) stops its run like
     * any cancelled coroutine. It is not a failure, so nothing is reported as one.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a cancelled caller's reconcile stops without reporting a failure`() = runTest {
        val reported = mutableListOf<ReconcileResult>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { reconciler.results.toList(reported) }
        coEvery { alertUseCase.currentAlerts(any()) } coAnswers { awaitCancellation() }

        val caller = launch { reconciler.reconcile(NOW) }
        runCurrent()
        caller.cancelAndJoin()

        assertTrue(caller.isCancelled)
        assertEquals(emptyList<ReconcileResult>(), reported)
    }

    private fun ReadingPlace.toPosition() = DevicePosition(latitude, longitude)

    /** A history row for the test's event, recorded at [time], told at [toldAt]. */
    private fun notifiedAt(time: Instant, toldAt: ReadingPlace = HOME) = NotifiedAlert(
        latitude = toldAt.latitude,
        longitude = toldAt.longitude,
        startDateTime = EVENT_START,
        endDateTime = EVENT_END,
        direction = PressureDirection.DROP.wireName,
        thresholdHpa = 6f,
        notifiedDateTime = time
    )
}
