package com.radami.migrainewatch.data.location

import com.radami.migrainewatch.data.preferences.SettingsOrigin
import com.radami.migrainewatch.data.preferences.UserPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** What started a run of [LocationUpkeep]. */
enum class LocationUpkeepTrigger {

    /** The user opened the app: a fix is read, since this may be the only chance to. */
    AppOpened,

    /** An hourly background run: no fix of its own, the system's wakes cover moves. */
    BackgroundRun
}

/**
 * Keeps "use my location" working: reads how closely the app can follow, keeps the system's
 * move subscription in step with it, and publishes it for the screens to show.
 *
 * Runs on every app open and every background run. Nothing here is stored: the permission is
 * read live each time. A problem is shown in the app, never by notification, so a user who
 * turned location off on purpose isn't nagged about it.
 */
class LocationUpkeep(
    private val preferences: UserPreferences,
    private val deviceLocation: DeviceLocation,
    private val follower: LocationFollower,
    private val refresher: LocationRefresher
) {
    private val _tracking = MutableStateFlow(deviceLocation.tracking())

    /** How closely the app can follow the device, as of the latest run. Screens show it. */
    val tracking: StateFlow<LocationTracking> = _tracking.asStateFlow()

    /**
     * Reads the tracking again without a full run. For screens coming back from a system
     * prompt the app didn't start here, such as onboarding's, where the state read at launch
     * would otherwise stay wrong until the next open.
     */
    fun refreshTracking() {
        _tracking.value = deviceLocation.tracking()
    }

    /** @return what the fix read on an app open led to; null when none was read. */
    suspend fun run(trigger: LocationUpkeepTrigger): LocationCheck? {
        val tracking = deviceLocation.tracking()
        _tracking.value = tracking

        // Unreadable settings say nothing about what the user wants, so nothing is changed.
        val settings = preferences.settings.first()
        if (settings.origin == SettingsOrigin.FALLBACK) return null

        // A chosen city needs no following.
        if (!settings.location.followsDevice) {
            follower.stop()
            return null
        }

        followIfAllowed(tracking)

        // Only an open app reads a fix of its own. In the background the system's wakes cover
        // moves, and a read there would need the very permission that may be missing.
        if (trigger != LocationUpkeepTrigger.AppOpened) return null
        if (tracking == LocationTracking.Off) return null

        val fix = deviceLocation.read() ?: return null
        return refresher.onFix(fix)
    }

    /**
     * Renews the subscription while background location is allowed. Android clears it on
     * reboot, and repeating the request replaces it, so every run can simply make it again.
     */
    private fun followIfAllowed(tracking: LocationTracking) {
        if (tracking == LocationTracking.Following) follower.start() else follower.stop()
    }
}
