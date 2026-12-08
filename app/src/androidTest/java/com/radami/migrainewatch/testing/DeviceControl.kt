package com.radami.migrainewatch.testing

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.location.LocationServices
import com.google.android.gms.tasks.Tasks
import com.radami.migrainewatch.data.location.DevicePosition
import java.util.concurrent.TimeUnit

/**
 * What a device test needs from the system around the app: permissions, and a position the
 * app believes. Everything goes through the real system services, so the app sees exactly
 * what it would on a phone.
 *
 * Permissions are only ever granted here, never revoked: revoking kills the app's process,
 * and with it the test. A test that needs one missing must run before any test grants it.
 */
class DeviceControl(private val context: Context) {

    private companion object {
        /** How long Play Services gets to accept a fake position before the test gives up. */
        const val PLAY_SERVICES_TIMEOUT_SECONDS = 10L

        /** Roughly what a network fix reports; enough to pick a forecast. */
        const val ACCURACY_METERS = 100f

        const val PROVIDER = "test"

        /** The flag a "Don't ask again" leaves on a permission. */
        const val USER_FIXED = "user-fixed"
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val packageName = context.packageName

    /** Approximate location while the app is open, as "While using the app" grants. */
    fun grantForegroundLocation() = grant(Manifest.permission.ACCESS_COARSE_LOCATION)

    /** "Allow all the time". Needs the foreground permission first, as on a phone. */
    fun grantBackgroundLocation() {
        grantForegroundLocation()
        grant(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }

    fun grantNotifications() = grant(Manifest.permission.POST_NOTIFICATIONS)

    /**
     * Background location as after "Don't ask again": the system refuses a request without
     * showing anything. Changes a flag only, so unlike a revoke it keeps the app running.
     */
    fun refuseBackgroundLocationForGood() =
        shell("pm set-permission-flags $packageName ${Manifest.permission.ACCESS_BACKGROUND_LOCATION} $USER_FIXED")

    /** Undoes [refuseBackgroundLocationForGood], so the system asks again. */
    fun allowAskingForBackgroundLocation() =
        shell("pm clear-permission-flags $packageName ${Manifest.permission.ACCESS_BACKGROUND_LOCATION} $USER_FIXED")

    /**
     * Whether "Allow all the time" is already granted. Reinstalling keeps permissions, so a
     * device used by hand before a run may have it; tests that need it missing check first.
     */
    fun hasBackgroundLocation(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * Makes Play Services report [position] to every app asking, this one's background
     * subscription included. Needs a location permission already granted.
     */
    fun fakePosition(position: DevicePosition) {
        shell("appops set $packageName android:mock_location allow")

        val location = Location(PROVIDER).apply {
            latitude = position.latitude
            longitude = position.longitude
            accuracy = ACCURACY_METERS
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }

        val client = LocationServices.getFusedLocationProviderClient(context)
        Tasks.await(client.setMockMode(true), PLAY_SERVICES_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        Tasks.await(client.setMockLocation(location), PLAY_SERVICES_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    /** Hands positions back to the real providers. Call after any test that faked one. */
    fun stopFakingPosition() {
        val client = LocationServices.getFusedLocationProviderClient(context)
        Tasks.await(client.setMockMode(false), PLAY_SERVICES_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun grant(permission: String) {
        instrumentation.uiAutomation.grantRuntimePermission(packageName, permission)
    }

    /** Runs [command] as the shell and waits for it, so its effect is in place on return. */
    private fun shell(command: String) {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }
}
