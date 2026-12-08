package com.radami.migrainewatch.data.location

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
