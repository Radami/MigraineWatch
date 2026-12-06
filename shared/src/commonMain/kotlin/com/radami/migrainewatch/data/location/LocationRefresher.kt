package com.radami.migrainewatch.data.location

import com.radami.migrainewatch.coroutines.catchingFailures
import com.radami.migrainewatch.data.preferences.CURRENT_LOCATION_NAME
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.LocationSource
import com.radami.migrainewatch.data.preferences.UNKNOWN_TIMEZONE
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.logging.Logger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/**
 * Turns a fix into a saved location, when it is a move. Saving is all it does: the repository
 * fetches for whatever place is saved, and the reconciler rebuilds the warnings for it.
 */
class LocationRefresher(
    private val preferences: UserPreferences,
    private val placeNamer: PlaceNamer,
    private val clock: Clock = Clock.System
) {
    private companion object {
        const val TAG = "LocationRefresher"
    }

    /**
     * One fix at a time. A background wake and an app open can bring the same move together;
     * the second must see it already saved, or both would save it and fetch twice.
     */
    private val oneAtATime = Mutex()

    suspend fun onFix(position: DevicePosition): LocationCheck = oneAtATime.withLock { check(position) }

    private suspend fun check(position: DevicePosition): LocationCheck {
        val saved = preferences.settings.first().location

        // A city the user chose stays put. Unreadable settings come back with no source, so
        // they land here too: nothing is saved over a store that can't be read.
        if (!saved.followsDevice) return LocationCheck.NotGps

        val savedPosition = DevicePosition(saved.lat, saved.lon)
        if (distanceMeters(savedPosition, position) < MIN_MOVE_METERS) return LocationCheck.Unchanged

        // Named once per move, not per fix. A failed lookup still saves the move: a forecast
        // for the right place under a plain name beats one for the wrong place.
        val name = catchingFailures { placeNamer.nameOf(position) }
            .onFailure { Logger.e(TAG, "Could not name the new place", it) }
            .getOrNull()
            ?: CURRENT_LOCATION_NAME

        val moved = LocationData(
            source = LocationSource.GPS,
            lat = position.latitude,
            lon = position.longitude,
            name = name,
            // A fix carries no zone; the first forecast fetch looks it up from the coordinates.
            timezone = UNKNOWN_TIMEZONE,
            since = clock.now()
        )

        // The user may have picked a city while the name was looked up.
        if (!preferences.saveDeviceMove(moved)) return LocationCheck.NotGps

        Logger.d(TAG, "Moved to $name")
        return LocationCheck.Moved
    }
}
