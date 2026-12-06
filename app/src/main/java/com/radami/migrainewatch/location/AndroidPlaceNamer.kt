package com.radami.migrainewatch.location

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import com.radami.migrainewatch.data.location.DevicePosition
import com.radami.migrainewatch.data.location.PlaceNamer
import com.radami.migrainewatch.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import kotlin.coroutines.resume

/**
 * Names a position with the platform geocoder, which asks Google. Open-Meteo can find a place
 * by name but can't name one from its coordinates.
 */
class AndroidPlaceNamer @Inject constructor(
    @ApplicationContext private val context: Context
) : PlaceNamer {

    private companion object {
        const val TAG = "PlaceNamer"

        /** The nearest address is the one that names the place. */
        const val MAX_RESULTS = 1
    }

    override suspend fun nameOf(position: DevicePosition): String? {
        if (!Geocoder.isPresent()) return null

        val geocoder = Geocoder(context, Locale.getDefault())
        return lookUp(geocoder, position)?.shortName()
    }

    private suspend fun lookUp(geocoder: Geocoder, position: DevicePosition): Address? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return suspendCancellableCoroutine { continuation ->
                geocoder.getFromLocation(
                    position.latitude,
                    position.longitude,
                    MAX_RESULTS,
                    object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) {
                            continuation.resume(addresses.firstOrNull())
                        }

                        override fun onError(errorMessage: String?) {
                            Logger.w(TAG, "Could not name the place: $errorMessage")
                            continuation.resume(null)
                        }
                    }
                )
            }
        }

        // Before Android 13 the lookup blocks on the network, so it runs off the caller's thread.
        return withContext(Dispatchers.IO) {
            try {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(position.latitude, position.longitude, MAX_RESULTS)?.firstOrNull()
            } catch (e: IOException) {
                Logger.w(TAG, "Could not name the place: ${e.message}")
                null
            }
        }
    }
}

/** City and country, "Zurich, Switzerland": short enough for a header and a notification. */
private fun Address.shortName(): String? {
    val city = locality ?: subAdminArea ?: adminArea
    return listOfNotNull(city, countryName).joinToString(", ").ifEmpty { null }
}
