package com.radami.migrainewatch.data.location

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
