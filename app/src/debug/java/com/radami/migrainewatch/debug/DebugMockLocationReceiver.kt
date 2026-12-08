package com.radami.migrainewatch.debug

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.SystemClock
import com.google.android.gms.location.LocationServices
import com.radami.migrainewatch.logging.Logger

/**
 * Feeds Play Services a fake position, so a move can be shown without travelling. Every app
 * asking Play Services for location gets it, including the background subscription, so this
 * drives the real wake path end to end.
 *
 * The app must first be allowed to fake positions:
 *
 * ```
 * adb shell appops set com.radami.migrainewatch.sandbox android:mock_location allow
 * adb shell am broadcast -n com.radami.migrainewatch.sandbox/com.radami.migrainewatch.debug.DebugMockLocationReceiver \
 *     -a com.radami.migrainewatch.DEBUG_MOCK_LOCATION --ef lat 47.37 --ef lon 8.54
 * ```
 *
 * Send `--ez off true` to stop faking; Play Services goes back to real positions. Debug builds
 * only: this class does not exist in a release APK.
 */
class DebugMockLocationReceiver : BroadcastReceiver() {

    private companion object {
        const val TAG = "DebugMockLocation"
        const val EXTRA_LAT = "lat"
        const val EXTRA_LON = "lon"
        const val EXTRA_OFF = "off"
        const val PROVIDER = "debug"

        /** Good enough for a forecast, and what a network fix typically reports. */
        const val ACCURACY_METERS = 100f
    }

    @SuppressLint("MissingPermission") // Mock mode needs the mock-location app op, not a permission.
    override fun onReceive(context: Context, intent: Intent) {
        val client = LocationServices.getFusedLocationProviderClient(context)

        // Turning it off needs no position.
        if (intent.getBooleanExtra(EXTRA_OFF, false)) {
            client.setMockMode(false)
                .addOnSuccessListener { Logger.d(TAG, "Mock mode off") }
                .addOnFailureListener { Logger.e(TAG, "Could not turn mock mode off", it) }
            return
        }

        if (!intent.hasExtra(EXTRA_LAT) || !intent.hasExtra(EXTRA_LON)) {
            Logger.w(TAG, "Pass --ef $EXTRA_LAT and --ef $EXTRA_LON, or --ez $EXTRA_OFF true")
            return
        }

        val location = Location(PROVIDER).apply {
            latitude = intent.getFloatExtra(EXTRA_LAT, 0f).toDouble()
            longitude = intent.getFloatExtra(EXTRA_LON, 0f).toDouble()
            accuracy = ACCURACY_METERS
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }

        // Mock mode first: Play Services ignores a fake position until it is on.
        val pending = goAsync()
        client.setMockMode(true)
            .continueWithTask { client.setMockLocation(location) }
            .addOnSuccessListener { Logger.d(TAG, "Faked ${location.latitude}, ${location.longitude}") }
            .addOnFailureListener { Logger.e(TAG, "Could not fake the position; is mock_location allowed?", it) }
            .addOnCompleteListener { pending.finish() }
    }
}
