package com.radami.migrainewatch.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.radami.migrainewatch.coroutines.catchingFailures
import com.radami.migrainewatch.data.location.DeviceLocation
import com.radami.migrainewatch.data.location.DevicePosition
import com.radami.migrainewatch.data.location.LocationTracking
import com.radami.migrainewatch.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Reads the device's position and the permission behind it, through Play Services. */
class AndroidDeviceLocation @Inject constructor(
    @ApplicationContext private val context: Context
) : DeviceLocation {

    private companion object {
        const val TAG = "DeviceLocation"

        /** A fix this recent is still where the user is, and comes back at once. */
        val FRESH_ENOUGH: Duration = 5.minutes

        /** How long to wait for a fresh fix before settling for the last one. */
        val LONGEST_WAIT: Duration = 10.seconds

        /** Balanced power: about a kilometre is plenty to pick a forecast, and settles fast. */
        val REQUEST: CurrentLocationRequest = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY)
            .setMaxUpdateAgeMillis(FRESH_ENOUGH.inWholeMilliseconds)
            .setDurationMillis(LONGEST_WAIT.inWholeMilliseconds)
            .build()
    }

    override fun tracking(): LocationTracking {
        if (!context.isLocationOn() || !context.hasForegroundLocation()) return LocationTracking.Off

        return if (context.hasBackgroundLocation()) LocationTracking.Following else LocationTracking.WhileOpen
    }

    /**
     * A recent fix at once, or a fresh one within [LONGEST_WAIT], falling back to the last one
     * the system holds. Null when neither is there; a failure is logged and treated the same.
     */
    @SuppressLint("MissingPermission") // Checked first: tracking() is Off without it.
    override suspend fun read(): DevicePosition? {
        if (tracking() == LocationTracking.Off) return null

        val client = LocationServices.getFusedLocationProviderClient(context)
        val location = catchingFailures {
            client.getCurrentLocation(REQUEST, null).await() ?: client.lastLocation.await()
        }
            .onFailure { Logger.e(TAG, "Could not read the device's location", it) }
            .getOrNull()
            ?: return null

        return DevicePosition(latitude = location.latitude, longitude = location.longitude)
    }
}

private fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** Coarse is all the app asks for; fine also counts, should the user have granted it. */
internal fun Context.hasForegroundLocation(): Boolean =
    isGranted(Manifest.permission.ACCESS_COARSE_LOCATION) || isGranted(Manifest.permission.ACCESS_FINE_LOCATION)

/** Before Android 10 there is no separate background permission: the foreground one covers it. */
internal fun Context.hasBackgroundLocation(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return hasForegroundLocation()

    return isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
}

private fun Context.isLocationOn(): Boolean =
    LocationManagerCompat.isLocationEnabled(getSystemService(LocationManager::class.java))
