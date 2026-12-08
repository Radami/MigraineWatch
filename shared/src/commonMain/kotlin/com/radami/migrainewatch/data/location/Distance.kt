package com.radami.migrainewatch.data.location

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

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
