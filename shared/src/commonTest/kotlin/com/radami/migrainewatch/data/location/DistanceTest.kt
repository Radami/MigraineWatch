package com.radami.migrainewatch.data.location

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The 10 km table from the proposal: noise and a trip across town are not moves; Zurich is. */
class DistanceTest {

    private companion object {
        val BERLIN = DevicePosition(52.52, 13.40)

        /** Close enough for distances read off a map. */
        const val TOLERANCE_METERS = 100.0
    }

    private fun assertAbout(expectedMeters: Double, actual: Double) =
        assertTrue(abs(expectedMeters - actual) < TOLERANCE_METERS, "expected about $expectedMeters m, was $actual m")

    @Test
    fun theSamePointIsNoDistance() = assertEquals(0.0, distanceMeters(BERLIN, BERLIN))

    @Test
    fun gpsNoiseIsWellUnderAMove() {
        val distance = distanceMeters(BERLIN, DevicePosition(52.53, 13.41))

        assertAbout(1_300.0, distance)
        assertTrue(distance < MIN_MOVE_METERS)
    }

    @Test
    fun aTripAcrossTownIsNotAMove() {
        val distance = distanceMeters(BERLIN, DevicePosition(52.48, 13.33))

        assertAbout(6_500.0, distance)
        assertTrue(distance < MIN_MOVE_METERS)
    }

    @Test
    fun zurichIsAMove() {
        val distance = distanceMeters(BERLIN, DevicePosition(47.37, 8.54))

        assertTrue(distance in 660_000.0..680_000.0, "was $distance m")
    }
}
