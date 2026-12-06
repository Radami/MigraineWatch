package com.radami.migrainewatch.location

import com.radami.migrainewatch.data.location.DeviceLocation
import com.radami.migrainewatch.data.location.DevicePosition
import com.radami.migrainewatch.data.location.LocationFollower
import com.radami.migrainewatch.data.location.LocationTracking
import com.radami.migrainewatch.data.location.PlaceNamer
import com.radami.migrainewatch.format.formatPlaceName
import com.radami.migrainewatch.logging.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.CLGeocoder
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.CLPlacemark
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLLocationAccuracyKilometer
import platform.Foundation.NSError
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

private const val TAG = "IosLocation"

/** How long to wait for a fix before giving up; the app is open and someone may be waiting. */
private val LONGEST_WAIT = 10.seconds

@OptIn(ExperimentalForeignApi::class)
private fun CLLocation.toPosition(): DevicePosition =
    coordinate.useContents { DevicePosition(latitude = latitude, longitude = longitude) }

/**
 * Reads the position and the permission through Core Location. Core Location calls a manager's
 * delegate back on the thread that made the manager, so every manager here is made on main.
 */
class IosDeviceLocation : DeviceLocation {

    override fun tracking(): LocationTracking {
        if (!CLLocationManager.locationServicesEnabled()) return LocationTracking.Off

        return when (CLLocationManager().authorizationStatus) {
            kCLAuthorizationStatusAuthorizedAlways -> LocationTracking.Following
            kCLAuthorizationStatusAuthorizedWhenInUse -> LocationTracking.WhileOpen
            else -> LocationTracking.Off
        }
    }

    override suspend fun read(): DevicePosition? {
        if (tracking() == LocationTracking.Off) return null

        return withContext(Dispatchers.Main) {
            val reader = OneFixReader()
            withTimeoutOrNull(LONGEST_WAIT) { reader.read() }
        }
    }
}

/** One fix from a manager of its own. Holds its delegate: the manager keeps only a weak reference. */
private class OneFixReader {

    private val manager = CLLocationManager().apply {
        // A kilometre is plenty to pick a forecast, and settles faster than a precise fix.
        desiredAccuracy = kCLLocationAccuracyKilometer
    }
    private val result = CompletableDeferred<DevicePosition?>()
    private val delegate = Delegate()

    suspend fun read(): DevicePosition? {
        manager.delegate = delegate
        manager.requestLocation()
        return result.await()
    }

    private inner class Delegate : NSObject(), CLLocationManagerDelegateProtocol {

        override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
            result.complete((didUpdateLocations.lastOrNull() as? CLLocation)?.toPosition())
        }

        override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
            Logger.e(TAG, "Could not read the device's location: ${didFailWithError.localizedDescription}")
            result.complete(null)
        }
    }
}

/**
 * Follows the device with significant location change: iOS wakes the app, relaunching it if
 * needed, after a move of roughly 500 m. [onMove] gets each fix; the 10 km rule is applied
 * there. Make it on the main thread, at launch, so a relaunch for a move finds it listening.
 */
class IosLocationFollower(private val onMove: (DevicePosition) -> Unit) : LocationFollower {

    private val manager = CLLocationManager()
    private val delegate = Delegate()

    init {
        manager.delegate = delegate
    }

    override fun start() {
        if (!CLLocationManager.significantLocationChangeMonitoringAvailable()) return

        manager.startMonitoringSignificantLocationChanges()
    }

    override fun stop() {
        manager.stopMonitoringSignificantLocationChanges()
    }

    private inner class Delegate : NSObject(), CLLocationManagerDelegateProtocol {

        override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
            val location = didUpdateLocations.lastOrNull() as? CLLocation ?: return
            onMove(location.toPosition())
        }

        override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
            Logger.e(TAG, "Significant location change failed: ${didFailWithError.localizedDescription}")
        }
    }
}

/** Names a position with Apple's geocoder: city and country, "Zurich, Switzerland". */
class IosPlaceNamer : PlaceNamer {

    override suspend fun nameOf(position: DevicePosition): String? =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                val geocoder = CLGeocoder()
                continuation.invokeOnCancellation { geocoder.cancelGeocode() }

                geocoder.reverseGeocodeLocation(CLLocation(position.latitude, position.longitude)) { placemarks, error ->
                    if (error != null) Logger.w(TAG, "Could not name the place: ${error.localizedDescription}")

                    val placemark = placemarks?.firstOrNull() as? CLPlacemark
                    continuation.resume(placemark?.shortName())
                }
            }
        }
}

private fun CLPlacemark.shortName(): String? =
    formatPlaceName(locality = locality, district = subAdministrativeArea, region = administrativeArea, country = country)
