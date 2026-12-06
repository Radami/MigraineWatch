package com.radami.migrainewatch.location

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.radami.migrainewatch.data.location.LocationFollower
import com.radami.migrainewatch.data.location.MIN_MOVE_METERS
import com.radami.migrainewatch.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.time.Duration.Companion.hours

/**
 * Asks Play Services to wake the app, through [LocationUpdateReceiver], whenever the device
 * moves [MIN_MOVE_METERS]. Play Services keeps the request after the app exits; a reboot
 * clears it, which is why every background run starts it again.
 */
class AndroidLocationFollower @Inject constructor(
    @ApplicationContext private val context: Context
) : LocationFollower {

    private companion object {
        const val TAG = "LocationFollower"

        /** Fixed, so starting again finds and replaces the earlier request. */
        const val REQUEST_CODE = 0

        /**
         * Low power uses cell towers and Wi-Fi, never GPS, so the battery cost is close to zero.
         * Hourly at most, and only after a real move.
         */
        val REQUEST: LocationRequest = LocationRequest.Builder(Priority.PRIORITY_LOW_POWER, 1.hours.inWholeMilliseconds)
            .setMinUpdateDistanceMeters(MIN_MOVE_METERS)
            .build()
    }

    private val client get() = LocationServices.getFusedLocationProviderClient(context)

    /** Mutable because Play Services adds the fix to it as an extra. */
    private val updates: PendingIntent
        get() = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, LocationUpdateReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )

    @SuppressLint("MissingPermission") // Checked first; the upkeep only starts this when following.
    override fun start() {
        if (!context.hasBackgroundLocation()) return

        client.requestLocationUpdates(REQUEST, updates)
            .addOnFailureListener { Logger.e(TAG, "Could not ask to follow the device", it) }
    }

    override fun stop() {
        client.removeLocationUpdates(updates)
            .addOnFailureListener { Logger.e(TAG, "Could not stop following the device", it) }
    }
}
