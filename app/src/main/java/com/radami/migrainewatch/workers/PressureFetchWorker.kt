package com.radami.migrainewatch.workers

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.radami.migrainewatch.coroutines.catchingFailures
import com.radami.migrainewatch.data.location.LocationUpkeep
import com.radami.migrainewatch.data.location.LocationUpkeepTrigger
import com.radami.migrainewatch.data.repository.PressureRepository
import com.radami.migrainewatch.data.repository.RefreshState
import com.radami.migrainewatch.domain.AlertReconciler
import com.radami.migrainewatch.logging.Logger
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

@HiltWorker
class PressureFetchWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val pressureRepository: PressureRepository,
    private val alertReconciler: AlertReconciler,
    private val locationUpkeep: LocationUpkeep
) : CoroutineWorker(appContext, params) {

    /**
     * The repository reports failure as a value rather than a thrown exception, so it must be
     * read explicitly or a failed run looks like a success.
     */
    override suspend fun doWork(): Result =
        // Neither call is meant to throw; one that does is a bug, so it is logged and retried
        // rather than lost. Cancellation passes through: WorkManager stopped this run on purpose.
        catchingFailures { refreshAndReconcile() }
            .onFailure { Logger.e(TAG, "Background refresh failed", it) }
            .getOrElse { Result.retry() }

    private suspend fun refreshAndReconcile(): Result {
        // Renews the move subscription and reads how closely the app may follow. Its own catch:
        // a location problem must not cost the forecast for the place already saved.
        catchingFailures { locationUpkeep.run(LocationUpkeepTrigger.BackgroundRun) }
            .onFailure { Logger.e(TAG, "Location upkeep failed", it) }

        val outcome = pressureRepository.refresh()

        // Reconcile always runs, even on a failed fetch: the clock has moved regardless,
        // and skipping it would leave warnings for events that already finished.
        alertReconciler.reconcile()

        return when (outcome) {
            // This run did not bring the app up to date, so retry on WorkManager's backoff
            // instead of waiting a full interval.
            RefreshState.Failed, RefreshState.InFlight -> Result.retry()

            RefreshState.Updated, RefreshState.NoReadings, RefreshState.NoLocation ->
                Result.success()
        }
    }

    companion object {
        private const val TAG = "PressureFetchWorker"
        private const val WORK_NAME = "pressure_fetch"
        private const val RUN_NOW_WORK_NAME = "pressure_fetch_now"

        /** How often the forecast is re-fetched. Open-Meteo publishes hourly, so this is as fine as the data gets. */
        const val REFRESH_INTERVAL_HOURS = 1L

        fun schedule(workManager: WorkManager) {
            val request = PeriodicWorkRequestBuilder<PressureFetchWorker>(
                REFRESH_INTERVAL_HOURS,
                TimeUnit.HOURS
            ).build()
            workManager.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        /**
         * Fetches once, now. The periodic work only starts a full interval after being
         * enqueued, so this is what makes a freshly opened app reconcile its warnings.
         */
        fun runNow(workManager: WorkManager) {
            workManager.enqueueUniqueWork(
                RUN_NOW_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<PressureFetchWorker>().build()
            )
        }
    }
}
