package com.radami.migrainewatch.format

import com.radami.migrainewatch.data.location.LocationTracking
import com.radami.migrainewatch.data.preferences.LocationData

/** Joins the parts of a one-line label, as everywhere else in the app. */
private const val SEPARATOR = " · "

private const val CHOSEN_CITY = "Chosen city"
private const val FOLLOWING = "From your location"
private const val WHILE_OPEN = "Updates only when you open the app"
private const val OFF = "Location is off"

/**
 * A warning's body: the place it is for, then its timing. Named on every warning, the same way
 * for every location, so a user who only sees warnings can tell which place one is about.
 * "Zurich, Switzerland · Starts Monday 21:00".
 */
fun formatWarningBody(placeName: String, timing: String): String = "$placeName$SEPARATOR$timing"

/** Joins a place's city and country; ", " reads naturally where the " · " separator wouldn't. */
private const val PLACE_SEPARATOR = ", "

/**
 * A place's name from a geocoder's answer: city and country, "Zurich, Switzerland". Short
 * enough for a header and a notification, and the same on both platforms.
 *
 * The city is the most local part the geocoder gave: the town, else the district, else the
 * region, so a rural fix still gets a name ("Graubünden, Switzerland").
 *
 * @param locality the town or city, when known.
 * @param district the area around it, such as a county ("subAdminArea" on Android).
 * @param region the state or canton ("adminArea" on Android).
 * @param country the country's name.
 * @return null when the geocoder gave none of these, so the caller falls back.
 */
fun formatPlaceName(locality: String?, district: String?, region: String?, country: String?): String? {
    val city = locality ?: district ?: region
    return listOfNotNull(city, country).joinToString(PLACE_SEPARATOR).ifEmpty { null }
}

/**
 * The line under the location's name: how it is kept up to date, and since when the app has
 * been using it, in the location's own zone.
 *
 * - A chosen city: "Chosen city", with no time; it never changes by itself.
 * - [LocationTracking.Following]: "From your location · since Sat 5 Dec, 09:10"
 * - [LocationTracking.WhileOpen]: "Updates only when you open the app · since …"
 * - [LocationTracking.Off]: "Location is off · using this since …"
 *
 * The time is left out on installs that saved the location before it was recorded.
 */
fun formatLocationStatus(location: LocationData, tracking: LocationTracking): String {
    if (!location.followsDevice) return CHOSEN_CITY

    val since = location.since
        ?.let { AppDateFormats.DAY_AND_TIME.format(it, location.zone) }

    return when (tracking) {
        LocationTracking.Following -> withSince(FOLLOWING, since?.let { "since $it" })
        LocationTracking.WhileOpen -> withSince(WHILE_OPEN, since?.let { "since $it" })
        LocationTracking.Off -> withSince(OFF, since?.let { "using this since $it" })
    }
}

/** Whether the status line is a problem the user should fix, and so drawn as a warning. */
fun LocationTracking.needsAttention(location: LocationData): Boolean =
    location.followsDevice && this != LocationTracking.Following

private fun withSince(state: String, since: String?): String =
    if (since == null) state else "$state$SEPARATOR$since"
