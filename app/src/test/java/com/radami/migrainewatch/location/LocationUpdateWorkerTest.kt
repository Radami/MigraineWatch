package com.radami.migrainewatch.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.radami.migrainewatch.data.location.DevicePosition
import com.radami.migrainewatch.data.location.LocationCheck
import com.radami.migrainewatch.data.location.LocationRefresher
import com.radami.migrainewatch.data.repository.PressureRepository
import com.radami.migrainewatch.data.repository.RefreshState
import com.radami.migrainewatch.domain.AlertReconciler
import com.radami.migrainewatch.domain.ReconcileResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A wake from the system hands one position to this worker. A move is fetched and its
 * warnings rebuilt straight away; anything else changes nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocationUpdateWorkerTest {

    private companion object {
        val ZURICH = DevicePosition(47.37, 8.54)

        /** WorkManager counts a work's runs from 0; a retry is any run after the first. */
        const val FIRST_ATTEMPT = 0
        const val FIRST_RETRY = 1
    }

    private val refresher = mockk<LocationRefresher>()
    private val repository = mockk<PressureRepository>()
    private val reconciler = mockk<AlertReconciler>()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setup() {
        coEvery { repository.refresh() } returns RefreshState.Updated
        coEvery { reconciler.reconcile(any()) } returns ReconcileResult.Success(pending = 0, cancelled = 0)
    }

    private fun runWorker(
        input: Data = LocationUpdateWorker.inputOf(ZURICH),
        attempt: Int = FIRST_ATTEMPT
    ): ListenableWorker.Result {
        val worker = TestListenableWorkerBuilder<LocationUpdateWorker>(context)
            .setInputData(input)
            .setRunAttemptCount(attempt)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ) = LocationUpdateWorker(appContext, workerParameters, refresher, repository, reconciler)
            })
            .build()

        return runBlocking { worker.doWork() }
    }

    @Test
    fun `a move is fetched, then its warnings rebuilt`() {
        coEvery { refresher.onFix(ZURICH) } returns LocationCheck.Moved

        assertEquals(ListenableWorker.Result.success(), runWorker())

        coVerifyOrder {
            refresher.onFix(ZURICH)
            repository.refresh()
            reconciler.reconcile(any())
        }
    }

    /** The move is saved either way; only its forecast is missing, so it's fetched again. */
    @Test
    fun `a move whose fetch fails is retried`() {
        coEvery { refresher.onFix(ZURICH) } returns LocationCheck.Moved
        coEvery { repository.refresh() } returns RefreshState.Failed

        assertEquals(ListenableWorker.Result.retry(), runWorker())

        // Warnings are rebuilt anyway, as the hourly fetch does: the clock has moved regardless.
        coVerify(exactly = 1) { reconciler.reconcile(any()) }
    }

    /** By the retry the move is saved, so the same fix reads as no move; it's fetched all the same. */
    @Test
    fun `a retry fetches although the fix no longer reads as a move`() {
        coEvery { refresher.onFix(ZURICH) } returns LocationCheck.Unchanged

        assertEquals(ListenableWorker.Result.success(), runWorker(attempt = FIRST_RETRY))

        coVerify(exactly = 1) { repository.refresh() }
        coVerify(exactly = 1) { reconciler.reconcile(any()) }
    }

    @Test
    fun `a position under 10 km away fetches nothing`() {
        coEvery { refresher.onFix(ZURICH) } returns LocationCheck.Unchanged

        assertEquals(ListenableWorker.Result.success(), runWorker())

        coVerify(exactly = 0) { repository.refresh() }
        coVerify(exactly = 0) { reconciler.reconcile(any()) }
    }

    @Test
    fun `a chosen city fetches nothing`() {
        coEvery { refresher.onFix(ZURICH) } returns LocationCheck.NotGps

        assertEquals(ListenableWorker.Result.success(), runWorker())

        coVerify(exactly = 0) { repository.refresh() }
    }

    @Test
    fun `work without a position fails without touching anything`() {
        assertEquals(ListenableWorker.Result.failure(), runWorker(Data.EMPTY))

        coVerify(exactly = 0) { refresher.onFix(any()) }
    }

    /** Retrying would repeat a bug, not recover a move: the next wake or open tries again. */
    @Test
    fun `an unexpected failure is not retried`() {
        coEvery { refresher.onFix(ZURICH) } throws IllegalStateException("broken")

        assertEquals(ListenableWorker.Result.failure(), runWorker())
    }
}
