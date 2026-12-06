package com.radami.migrainewatch.data.location

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Where the device is, as precisely as the user allowed: enough to pick a forecast for. */
data class DevicePosition(val latitude: Double, val longitude: Double)

/**
 * How closely the app can follow the device right now. Read from the system every time and
 * never stored: the user can change the permission at any moment, from outside the app.
 */
enum class LocationTracking {

    /** Background location: the system wakes the app when the device moves. */
    Following,

    /** Location only while the app is open, so it updates only when the user opens it. */
    WhileOpen,

    /** No location permission, or location is turned off on the device. */
    Off
}

/** The device's position, read without ever prompting the user. */
interface DeviceLocation {

    fun tracking(): LocationTracking

    /** One fix, or null when none comes in time or the app may not ask. */
    suspend fun read(): DevicePosition?
}

/**
 * Asks the system to wake the app when the device moves. Both calls can be repeated safely:
 * starting again replaces the earlier request rather than adding a second.
 */
interface LocationFollower {
    fun start()
    fun stop()
}

/** A readable name for a position: city and country. Null when the lookup fails. */
interface PlaceNamer {
    suspend fun nameOf(position: DevicePosition): String?
}

/** What one fix led to. */
enum class LocationCheck {

    /** The saved location is a city the user chose, which a fix never replaces. */
    NotGps,

    /** Under [MIN_MOVE_METERS] from the saved location: nothing is written. */
    Unchanged,

    /** Far enough to be a new place, which is now saved. */
    Moved
}

/**
 * How far the device must be from the saved location for a fix to count as a move. Smaller
 * changes are GPS noise or a trip across town, and a pressure forecast barely differs.
 */
const val MIN_MOVE_METERS = 10_000f

/** The mean radius of the Earth, which the distance below treats as a sphere. */
private const val EARTH_RADIUS_METERS = 6_371_008.8

/** Great-circle distance between two positions, in metres (haversine). */
fun distanceMeters(from: DevicePosition, to: DevicePosition): Double {
    val fromLat = from.latitude.toRadians()
    val toLat = to.latitude.toRadians()
    val dLat = toLat - fromLat
    val dLon = (to.longitude - from.longitude).toRadians()

    val h = sin(dLat / 2).pow(2) + cos(fromLat) * cos(toLat) * sin(dLon / 2).pow(2)
    return 2 * EARTH_RADIUS_METERS * asin(sqrt(h))
}

private fun Double.toRadians(): Double = this * kotlin.math.PI / 180
