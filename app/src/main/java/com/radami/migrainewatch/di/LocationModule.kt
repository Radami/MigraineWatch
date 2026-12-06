package com.radami.migrainewatch.di

import com.radami.migrainewatch.data.location.DeviceLocation
import com.radami.migrainewatch.data.location.LocationFollower
import com.radami.migrainewatch.data.location.LocationRefresher
import com.radami.migrainewatch.data.location.LocationUpkeep
import com.radami.migrainewatch.data.location.PlaceNamer
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.location.AndroidDeviceLocation
import com.radami.migrainewatch.location.AndroidLocationFollower
import com.radami.migrainewatch.location.AndroidPlaceNamer
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** The Android side of following the device, and the shared classes built from it. */
@Module
@InstallIn(SingletonComponent::class)
abstract class LocationModule {

    @Binds
    abstract fun bindDeviceLocation(impl: AndroidDeviceLocation): DeviceLocation

    @Binds
    abstract fun bindLocationFollower(impl: AndroidLocationFollower): LocationFollower

    @Binds
    abstract fun bindPlaceNamer(impl: AndroidPlaceNamer): PlaceNamer

    companion object {

        @Provides
        @Singleton
        fun provideLocationRefresher(preferences: UserPreferences, placeNamer: PlaceNamer): LocationRefresher =
            LocationRefresher(preferences, placeNamer)

        /** One for the process: it holds the tracking state the screens show. */
        @Provides
        @Singleton
        fun provideLocationUpkeep(
            preferences: UserPreferences,
            deviceLocation: DeviceLocation,
            follower: LocationFollower,
            refresher: LocationRefresher
        ): LocationUpkeep = LocationUpkeep(preferences, deviceLocation, follower, refresher)
    }
}
