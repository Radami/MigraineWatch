package com.radami.migrainewatch.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.WorkManager
import com.google.android.gms.location.LocationResult
import com.radami.migrainewatch.data.location.DevicePosition

/**
 * Where Play Services delivers a move. A receiver gets about ten seconds, too little to name
 * a place and fetch a forecast, so it only hands the fix to [LocationUpdateWorker].
 */
class LocationUpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val location = LocationResult.extractResult(intent)?.lastLocation ?: return

        LocationUpdateWorker.enqueue(
            WorkManager.getInstance(context),
            DevicePosition(latitude = location.latitude, longitude = location.longitude)
        )
    }
}
