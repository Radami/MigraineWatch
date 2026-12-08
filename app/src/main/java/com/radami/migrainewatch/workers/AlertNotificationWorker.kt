package com.radami.migrainewatch.workers

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.radami.migrainewatch.data.local.dao.NotifiedAlertDao
import com.radami.migrainewatch.data.model.NotifiedAlert
import com.radami.migrainewatch.data.model.ReadingPlace
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.domain.AlertNotificationDecider
import com.radami.migrainewatch.domain.AlertPhase
import com.radami.migrainewatch.domain.AlertWindow
import com.radami.migrainewatch.domain.PressureAlertUseCase
import com.radami.migrainewatch.domain.PressureDirection
import com.radami.migrainewatch.domain.covers
import com.radami.migrainewatch.domain.isSameEventAs
import com.radami.migrainewatch.notifications.AlertNotifier
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import com.radami.migrainewatch.data.model.toDeliveredWarning
import kotlinx.datetime.toJavaZoneId
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Fires at the lead time worked out by [com.radami.migrainewatch.domain.AlertReconciler]
 * and posts the warning for one event.
 */
@HiltWorker
class AlertNotificationWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val alertUseCase: PressureAlertUseCase,
    private val notifiedAlertDao: NotifiedAlertDao,
    private val userPreferences: UserPreferences,
    private val notifier: AlertNotifier
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val alert = inputData.toAlertWindow() ?: return Result.failure()

        // The switch may have been turned off after this was scheduled.
        val settings = userPreferences.settings.first()
        if (!settings.notificationsEnabled) return Result.success()

        // The scheduler cancels events that leave the forecast, but up to an hour can pass
        // between reconciles, so confirm the event is still there before waking the user.
        val now = Clock.System.now()
        val stillForecast = alertUseCase.currentAlerts(now)
            .any { it.isSameEventAs(alert) }
        if (!stillForecast) return Result.success()

        // Matched on the event, not merely on direction: an unrelated drop announced this
        // morning must not silence a genuinely new one this evening. And on where the user was
        // told: the same drop announced at home covers the office, but not another country.
        val place = settings.knownPlace
        val alreadySent = notifiedAlertDao
            .getNotifiedSince(now - AlertNotificationDecider.NOTIFICATION_LOOKBACK)
            .mapNotNull { it.toDeliveredWarning() }
            .any { it.covers(alert, place) }
        if (alreadySent) return Result.success()

        // Read now rather than carried from the scheduler: work can run hours after its delay
        // expires, by which time an event that was still ahead has started.
        val phase = AlertPhase.of(alert, now)
        if (!notifier.notify(alert, phase, settings.location.zone.toJavaZoneId(), settings.location.name)) return Result.retry()

        // Unassigned when the settings can't say where: such a warning counts anywhere.
        val toldAt = place ?: ReadingPlace.Unassigned
        notifiedAlertDao.insert(
            NotifiedAlert(
                latitude = toldAt.latitude,
                longitude = toldAt.longitude,
                startDateTime = alert.start,
                endDateTime = alert.end,
                direction = alert.direction.wireName,
                thresholdHpa = settings.alertThresholdHpa,
                notifiedDateTime = now
            )
        )
        return Result.success()
    }

    companion object {
        private const val KEY_START_EPOCH = "startEpoch"
        private const val KEY_END_EPOCH = "endEpoch"
        private const val KEY_DELTA = "delta"
        private const val KEY_DIRECTION = "direction"

        fun inputDataFor(alert: AlertWindow) = workDataOf(
            KEY_START_EPOCH to alert.start.epochSeconds,
            KEY_END_EPOCH to alert.end.epochSeconds,
            KEY_DELTA to alert.delta,
            KEY_DIRECTION to alert.direction.wireName
        )

        private fun androidx.work.Data.toAlertWindow(): AlertWindow? {
            val start = getLong(KEY_START_EPOCH, -1L)
            val end = getLong(KEY_END_EPOCH, -1L)
            // Work can outlive the version that enqueued it, so a direction this build
            // cannot read fails the whole item rather than being defaulted to one of them.
            val direction = getString(KEY_DIRECTION)?.let { PressureDirection.ofWireName(it) }
            if (start < 0 || end < 0 || direction == null) return null

            return AlertWindow(
                start = Instant.fromEpochSeconds(start),
                end = Instant.fromEpochSeconds(end),
                delta = getFloat(KEY_DELTA, 0f),
                direction = direction
            )
        }
    }
}
