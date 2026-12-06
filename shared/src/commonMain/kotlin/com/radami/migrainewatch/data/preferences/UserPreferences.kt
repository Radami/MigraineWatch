package com.radami.migrainewatch.data.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.radami.migrainewatch.data.model.ReadingPlace
import com.radami.migrainewatch.logging.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.datetime.IllegalTimeZoneException
import kotlinx.datetime.TimeZone
import okio.IOException
import kotlin.time.Instant

/** Stored when a location's zone hasn't been looked up yet; see [LocationData.knownZone]. */
const val UNKNOWN_TIMEZONE = ""

/**
 * What GPS locations stored before the zone was looked up at all. Not a real lookup result,
 * so it counts as unknown too, and those installs repair it on their next refresh.
 */
private const val LEGACY_UNKNOWN_TIMEZONE = "UTC"

/** Stored in 0 for "no time recorded": a missing key and an old install read the same. */
private const val NO_TIME = 0L

/** How the saved location was picked, as stored. */
object LocationSource {

    /** The device's own position, which the app keeps following. */
    const val GPS = "gps"

    /** A city the user searched for; it stays put. */
    const val MANUAL = "manual"
}

/** What a device position is called when the geocoder can't name it. Never coordinates. */
const val CURRENT_LOCATION_NAME = "Current location"

data class LocationData(
    val source: String = "",       // LocationSource.GPS | LocationSource.MANUAL
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val name: String = "",
    val timezone: String = UNKNOWN_TIMEZONE,
    /** When the app arrived at this place, not when it last looked. Null on older installs. */
    val since: Instant? = null
) {
    /** Whether this location follows the device, rather than being a city the user chose. */
    val followsDevice: Boolean get() = source == LocationSource.GPS

    /**
     * The location's own zone, or null until it's known. Unknown for a GPS fix, which comes
     * without one, and for a city the geocoder gave none for; the next forecast fetch looks
     * it up from the coordinates. An unparseable id counts as unknown so that lookup
     * replaces it.
     */
    val knownZone: TimeZone?
        get() {
            if (timezone == UNKNOWN_TIMEZONE || timezone == LEGACY_UNKNOWN_TIMEZONE) return null

            return try {
                TimeZone.of(timezone)
            } catch (e: IllegalTimeZoneException) {
                null
            }
        }

    /**
     * The zone the app counts this location's days and times in. Until the location's own is
     * known, the device's: an unknown zone is almost always a GPS fix, so the user is there.
     */
    val zone: TimeZone get() = knownZone ?: TimeZone.currentSystemDefault()
}

/** Where an [AppSettings] value came from. */
enum class SettingsOrigin {

    /** Read from the store. */
    STORED,

    /**
     * The defaults, standing in while the store can't be read. Says nothing about what the user
     * set, so a watcher must not read a change into it (no location here is not a move).
     */
    FALLBACK
}

data class AppSettings(
    val alertThresholdHpa: Float = AlertSensitivity.Default.thresholdHpa,
    /** Whether the user wants alerts, not whether the system will deliver them. Tracked separately. */
    val notificationsEnabled: Boolean = true,
    val notificationPermissionRequested: Boolean = false,
    val onboardingComplete: Boolean = false,
    val location: LocationData = LocationData(),
    /**
     * The place the queued and delivered warnings were worked out for. Null until the first
     * reconcile with a location set. See AlertReconciler for why it is kept.
     */
    val warningsPlace: ReadingPlace? = null,
    /** Whether the user was asked for background location, so the question comes only once. */
    val backgroundLocationAsked: Boolean = false,
    val origin: SettingsOrigin = SettingsOrigin.STORED
) {
    /** The preset the stored threshold corresponds to, for screens that offer the choice. */
    val alertSensitivity: AlertSensitivity get() = AlertSensitivity.forThreshold(alertThresholdHpa)
}

class UserPreferences(
    private val dataStore: DataStore<Preferences>
) {
    private companion object {
        const val TAG = "UserPreferences"

        /** Delay before retrying a failed read: long enough to avoid a tight loop, short enough to heal fast. */
        const val READ_RETRY_MILLIS = 10_000L
    }

    private object Keys {
        val LOCATION_SOURCE = stringPreferencesKey("location_source")
        val LOCATION_LAT = doublePreferencesKey("location_lat")
        val LOCATION_LON = doublePreferencesKey("location_lon")
        val LOCATION_NAME = stringPreferencesKey("location_name")
        val LOCATION_TIMEZONE = stringPreferencesKey("location_timezone")
        val ALERT_THRESHOLD = floatPreferencesKey("alert_threshold_hpa")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val NOTIFICATION_PERMISSION_REQUESTED =
            booleanPreferencesKey("notification_permission_requested")
        val ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")
        val WARNINGS_LAT = doublePreferencesKey("warnings_lat")
        val WARNINGS_LON = doublePreferencesKey("warnings_lon")
        val LOCATION_SINCE = longPreferencesKey("location_since")
        val BACKGROUND_LOCATION_ASKED = booleanPreferencesKey("background_location_asked")
    }

    /**
     * Falls back to defaults on a read failure and keeps the flow alive: letting it throw
     * would crash a screen's viewModelScope and kill PressureRepository's move-watcher.
     * [retryWhen] resubscribes so it recovers if the store heals; `catch` would not.
     * The defaults are marked [SettingsOrigin.FALLBACK], so watchers can tell them from a change.
     */
    val settings: Flow<AppSettings> = dataStore.data.map { prefs ->
        AppSettings(
            alertThresholdHpa = prefs[Keys.ALERT_THRESHOLD] ?: AlertSensitivity.Default.thresholdHpa,
            notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
            notificationPermissionRequested =
                prefs[Keys.NOTIFICATION_PERMISSION_REQUESTED] ?: false,
            onboardingComplete = prefs[Keys.ONBOARDING_COMPLETE] ?: false,
            location = LocationData(
                source = prefs[Keys.LOCATION_SOURCE] ?: "",
                lat = prefs[Keys.LOCATION_LAT] ?: 0.0,
                lon = prefs[Keys.LOCATION_LON] ?: 0.0,
                name = prefs[Keys.LOCATION_NAME] ?: "",
                timezone = prefs[Keys.LOCATION_TIMEZONE] ?: UNKNOWN_TIMEZONE,
                since = instantOf(prefs[Keys.LOCATION_SINCE])
            ),
            warningsPlace = warningsPlaceOf(prefs),
            backgroundLocationAsked = prefs[Keys.BACKGROUND_LOCATION_ASKED] ?: false
        )
    }.retryWhen { cause, attempt ->
        if (cause !is IOException) return@retryWhen false
        Logger.e(TAG, "Could not read settings; falling back to defaults", cause)

        // Emit only once, on the first failure, not on every retry attempt.
        if (attempt == 0L) emit(AppSettings(origin = SettingsOrigin.FALLBACK))

        delay(READ_RETRY_MILLIS)
        true
    }

    /** Null unless both halves are stored: they are only ever written together. */
    private fun warningsPlaceOf(prefs: Preferences): ReadingPlace? {
        val latitude = prefs[Keys.WARNINGS_LAT] ?: return null
        val longitude = prefs[Keys.WARNINGS_LON] ?: return null

        return ReadingPlace(latitude, longitude)
    }

    private fun instantOf(epochSeconds: Long?): Instant? =
        epochSeconds?.takeIf { it != NO_TIME }?.let { Instant.fromEpochSeconds(it) }

    suspend fun saveLocation(data: LocationData) {
        dataStore.edit { prefs -> prefs.writeLocation(data) }
    }

    /**
     * Saves [data], a place the device moved to, unless the user picked a city meanwhile: a
     * fix that lands while they search must not replace what they chose.
     *
     * @return whether it was saved.
     */
    suspend fun saveDeviceMove(data: LocationData): Boolean {
        var saved = false
        dataStore.edit { prefs ->
            if (prefs[Keys.LOCATION_SOURCE] != LocationSource.GPS) return@edit

            prefs.writeLocation(data)
            saved = true
        }
        return saved
    }

    private fun MutablePreferences.writeLocation(data: LocationData) {
        this[Keys.LOCATION_SOURCE] = data.source
        this[Keys.LOCATION_LAT] = data.lat
        this[Keys.LOCATION_LON] = data.lon
        this[Keys.LOCATION_NAME] = data.name
        this[Keys.LOCATION_TIMEZONE] = data.timezone
        this[Keys.LOCATION_SINCE] = data.since?.epochSeconds ?: NO_TIME
    }

    suspend fun setBackgroundLocationAsked() {
        dataStore.edit { it[Keys.BACKGROUND_LOCATION_ASKED] = true }
    }

    /**
     * Records [timezone] as [location]'s zone, unless the stored location has moved on since:
     * a lookup that finishes after the user picked somewhere else must not relabel it.
     */
    suspend fun adoptTimezone(location: LocationData, timezone: String) {
        dataStore.edit { prefs ->
            val sameLocation = prefs[Keys.LOCATION_LAT] == location.lat &&
                prefs[Keys.LOCATION_LON] == location.lon
            if (!sameLocation) return@edit

            prefs[Keys.LOCATION_TIMEZONE] = timezone
        }
    }

    /** Records the place the warnings are now worked out for; see [AppSettings.warningsPlace]. */
    suspend fun setWarningsPlace(place: ReadingPlace) {
        dataStore.edit { prefs ->
            prefs[Keys.WARNINGS_LAT] = place.latitude
            prefs[Keys.WARNINGS_LON] = place.longitude
        }
    }

    /** Takes the preset rather than a raw value so an off-menu threshold can't be stored. */
    suspend fun setAlertSensitivity(sensitivity: AlertSensitivity) {
        dataStore.edit { it[Keys.ALERT_THRESHOLD] = sensitivity.thresholdHpa }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.NOTIFICATIONS_ENABLED] = enabled }
    }

    /** Marks the permission dialog as shown; separates "not asked yet" from "refused". */
    suspend fun setNotificationPermissionRequested(requested: Boolean) {
        dataStore.edit { it[Keys.NOTIFICATION_PERMISSION_REQUESTED] = requested }
    }

    suspend fun setOnboardingComplete(complete: Boolean) {
        dataStore.edit { it[Keys.ONBOARDING_COMPLETE] = complete }
    }
}
