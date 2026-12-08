package com.radami.migrainewatch.data.location

/**
 * Asks the system to wake the app when the device moves. Both calls can be repeated safely:
 * starting again replaces the earlier request rather than adding a second.
 */
interface LocationFollower {
    fun start()
    fun stop()
}
