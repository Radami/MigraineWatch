package com.radami.migrainewatch.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.TaskStackBuilder
import com.radami.migrainewatch.MainActivity
import com.radami.migrainewatch.R
import com.radami.migrainewatch.domain.AlertPhase
import com.radami.migrainewatch.domain.AlertWindow
import androidx.compose.ui.graphics.toArgb
import com.radami.migrainewatch.format.formatAlertHeadline
import com.radami.migrainewatch.format.AlertTimingDetail
import com.radami.migrainewatch.format.formatAlertTiming
import com.radami.migrainewatch.format.formatWarningBody
import com.radami.migrainewatch.logging.Logger
import com.radami.migrainewatch.ui.theme.BrandTerracottaLight
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.datetime.toKotlinTimeZone

/** Posts pressure alerts to the system tray and opens the Pressure screen on tap. */
@Singleton
class AlertNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val permissions: AndroidNotificationPermissions
) {
    private companion object {
        const val TAG = "AlertNotifier"
        const val CHANNEL_ID = "pressure_alerts"
    }

    /** Safe to call repeatedly; creating an existing channel is a no-op. */
    fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.alert_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.alert_channel_description)
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /**
     * Posts a warning for [alert] at [placeName], worded for its [phase] with times in [zone].
     * The place is named on every warning, so one read on its own says where it applies. Returns whether
     * it reached the tray, so a notification lost to a revoked permission is retried, not
     * marked as sent.
     */
    fun notify(alert: AlertWindow, phase: AlertPhase, zone: ZoneId, placeName: String): Boolean {
        if (!permissions.canPost()) {
            Logger.w(TAG, "Notifications not permitted; skipping alert at ${alert.start}")
            return false
        }

        ensureChannel()

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pressure)
            // Tints the mark in the shade. The status bar always draws a small icon white,
            // so this is the one place the notification can carry the app's own colour.
            .setColor(BrandTerracottaLight.toArgb())
            .setContentTitle(formatAlertHeadline(alert.delta, alert.direction))
            .setContentText(
                formatWarningBody(
                    placeName = placeName,
                    timing = formatAlertTiming(alert, phase, AlertTimingDetail.WithEnd, zone.toKotlinTimeZone())
                )
            )
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(detailIntent(alert))
            .build()

        return runCatching {
            NotificationManagerCompat.from(context).notify(notificationId(alert), notification)
            true
        }.getOrElse { error ->
            // Permission can be revoked between the check above and posting.
            Logger.e(TAG, "Failed to post alert notification", error)
            false
        }
    }

    /**
     * Opens the Pressure screen, which shades the event on its chart. The alert itself is not
     * passed along; the screen re-reads the same detection instead of trusting a stale copy.
     */
    private fun detailIntent(alert: AlertWindow): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.Tab.PRESSURE.name)
        }

        return TaskStackBuilder.create(context)
            .addNextIntentWithParentStack(intent)
            .getPendingIntent(
                notificationId(alert),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )!!
    }

    /**
     * Stable per event, so a re-posted warning replaces the old one instead of stacking up.
     * Hashed on the wire name, not the enum constant, since the constant's hash code differs
     * between processes and would strand the old notification in the tray.
     */
    private fun notificationId(alert: AlertWindow): Int =
        (alert.start.epochSeconds / 60).toInt() * 31 + alert.direction.wireName.hashCode()
}
