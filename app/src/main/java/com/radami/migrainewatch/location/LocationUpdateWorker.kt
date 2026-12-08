package com.radami.migrainewatch.location

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.radami.migrainewatch.coroutines.catchingFailures
import com.radami.migrainewatch.data.location.DevicePosition
import com.radami.migrainewatch.data.location.LocationCheck
import com.radami.migrainewatch.data.location.LocationRefresher
import com.radami.migrainewatch.data.repository.PressureRepository
import com.radami.migrainewatch.data.repository.RefreshState
import com.radami.migrainewatch.domain.AlertReconciler
import com.radami.migrainewatch.logging.Logger
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Handles one move: saves it if it is one, then fetches and rebuilds the warnings for the new
 * place right away, rather than waiting up to an hour for the next background run.
 */
@HiltWorker
class LocationUpdateWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val refresher: LocationRefresher,
    private val pressureRepository: PressureRepository,
    private val alertReconciler: AlertReconciler
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val position = positionOf(inputData.getDouble(KEY_LATITUDE, Double.NaN), inputData.getDouble(KEY_LONGITUDE, Double.NaN))
        if (position == null) {
            Logger.e(TAG, "A location update arrived without a position")
            return Result.failure()
        }

        // A failure here is a bug, not a lost move: the next wake or app open tries again.
        return catchingFailures { handle(position) }
            .onFailure { Logger.e(TAG, "Could not handle a location update", it) }
            .getOrElse { Result.failure() }
    }

    private suspend fun handle(position: DevicePosition): Result {
        // A retry follows a move already saved, so the same fix now reads as no move. Only
        // the first run asks; a retry goes straight to the fetch that failed.
        val retry = runAttemptCount > FIRST_ATTEMPT
        if (!retry && refresher.onFix(position) != LocationCheck.Moved) return Result.success()

        val outcome = pressureRepository.refresh()

        // Always runs, as in the hourly fetch: the clock has moved even if the fetch failed.
        alertReconciler.reconcile()

        // The new place has no forecast yet, and the hourly fetch may be up to an hour away,
        // so a failed fetch is retried on WorkManager's backoff.
        if (outcome == RefreshState.Failed) return Result.retry()

        return Result.success()
    }

    private fun positionOf(latitude: Double, longitude: Double): DevicePosition? {
        if (latitude.isNaN() || longitude.isNaN()) return null

        return DevicePosition(latitude, longitude)
    }

    companion object {
        private const val TAG = "LocationUpdateWorker"

        /** WorkManager counts a work's runs from 0; any later run is a retry. */
        private const val FIRST_ATTEMPT = 0
        private const val WORK_NAME = "location_update"
        private const val KEY_LATITUDE = "latitude"
        private const val KEY_LONGITUDE = "longitude"

        /** The newest fix replaces one still waiting: only where the device is now matters. */
        fun enqueue(workManager: WorkManager, position: DevicePosition) {
            val request = OneTimeWorkRequestBuilder<LocationUpdateWorker>()
                .setInputData(inputOf(position))
                .build()

            workManager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        /** The work's input for [position]; tests build the worker from it too. */
        internal fun inputOf(position: DevicePosition): Data =
            workDataOf(KEY_LATITUDE to position.latitude, KEY_LONGITUDE to position.longitude)
    }
}
