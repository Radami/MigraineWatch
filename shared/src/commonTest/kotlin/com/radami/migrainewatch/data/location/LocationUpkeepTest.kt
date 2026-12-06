package com.radami.migrainewatch.data.location

import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.testing.InMemoryDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocationUpkeepTest {

    private class FakeDevice(var tracking: LocationTracking, var fix: DevicePosition? = null) : DeviceLocation {
        var reads = 0

        override fun tracking(): LocationTracking = tracking

        override suspend fun read(): DevicePosition? {
            reads++
            return fix
        }
    }

    private class FakeFollower : LocationFollower {
        var following = false
        var starts = 0

        override fun start() {
            following = true
            starts++
        }

        override fun stop() {
            following = false
        }
    }

    private val preferences = UserPreferences(InMemoryDataStore())
    private val device = FakeDevice(LocationTracking.Following)
    private val follower = FakeFollower()
    private val upkeep = LocationUpkeep(
        preferences = preferences,
        deviceLocation = device,
        follower = follower,
        refresher = LocationRefresher(preferences, FakePlaceNamer(), FixedClock(Trip.LANDED))
    )

    private suspend fun backgroundRunWith(tracking: LocationTracking) {
        device.tracking = tracking
        upkeep.run(LocationUpkeepTrigger.BackgroundRun)
    }

    @Test
    fun everyBackgroundRunRenewsTheSubscriptionWhileFollowing() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)

        upkeep.run(LocationUpkeepTrigger.BackgroundRun)
        upkeep.run(LocationUpkeepTrigger.BackgroundRun)

        assertEquals(2, follower.starts)
    }

    /** Losing background access stops the subscription; getting it back starts it again. */
    @Test
    fun theSubscriptionFollowsThePermission() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)

        backgroundRunWith(LocationTracking.WhileOpen)
        assertFalse(follower.following)

        backgroundRunWith(LocationTracking.Following)
        assertTrue(follower.following)
    }

    @Test
    fun openingTheAppReadsAFixAndSavesTheMove() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)
        device.tracking = LocationTracking.WhileOpen
        device.fix = Trip.ZURICH

        assertEquals(LocationCheck.Moved, upkeep.run(LocationUpkeepTrigger.AppOpened))
        assertEquals("Zurich, Switzerland", preferences.settings.first().location.name)
    }

    /** In the background the system's wakes cover moves. */
    @Test
    fun aBackgroundRunReadsNoFix() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)
        device.fix = Trip.ZURICH

        assertNull(upkeep.run(LocationUpkeepTrigger.BackgroundRun))
        assertEquals(0, device.reads)
    }

    @Test
    fun withLocationOffNoFixIsRead() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)
        device.tracking = LocationTracking.Off

        upkeep.run(LocationUpkeepTrigger.AppOpened)

        assertEquals(0, device.reads)
    }

    @Test
    fun aChosenCityStopsFollowing() = runTest {
        preferences.saveLocation(Trip.ZURICH_CHOSEN)
        follower.following = true

        backgroundRunWith(LocationTracking.Following)

        assertFalse(follower.following)
        assertEquals(0, device.reads)
    }

    @Test
    fun trackingIsPublishedOnEachRun() = runTest {
        preferences.saveLocation(Trip.BERLIN_GPS)

        backgroundRunWith(LocationTracking.WhileOpen)

        assertEquals(LocationTracking.WhileOpen, upkeep.tracking.value)
    }

    /** Onboarding's prompt is answered after launch; coming back must show the new answer. */
    @Test
    fun refreshingReadsTheTrackingWithoutARun() {
        device.tracking = LocationTracking.WhileOpen

        upkeep.refreshTracking()

        assertEquals(LocationTracking.WhileOpen, upkeep.tracking.value)
        assertEquals(0, device.reads)
        assertEquals(0, follower.starts)
    }
}
