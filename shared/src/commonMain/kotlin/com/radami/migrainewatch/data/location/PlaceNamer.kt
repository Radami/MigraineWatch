package com.radami.migrainewatch.data.location

/** A readable name for a position: city and country. Null when the lookup fails. */
interface PlaceNamer {
    suspend fun nameOf(position: DevicePosition): String?
}
