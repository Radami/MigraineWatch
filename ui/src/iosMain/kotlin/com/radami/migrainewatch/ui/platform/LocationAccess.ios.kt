package com.radami.migrainewatch.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.darwin.NSObject

/** The button in iOS's own prompt that grants background location. */
private const val ALWAYS_ALLOW_LABEL = "Change to Always Allow"

@Composable
actual fun rememberLocationAccessRequest(onFinished: () -> Unit): (LocationAccessAsk) -> Unit {
    val finished by rememberUpdatedState(onFinished)

    // Created during composition, so on the main thread, where Core Location then calls back.
    val asker = remember { AlwaysAuthorizationAsker { finished() } }

    return remember(asker) { { ask -> asker.request(ask) } }
}

@Composable
actual fun backgroundLocationOptionLabel(): String = ALWAYS_ALLOW_LABEL

/**
 * Asks for "Always" the way iOS allows: "While Using" first if nobody has answered yet, then
 * the upgrade prompt. iOS shows that prompt once per install and then silently ignores the
 * request, so a later fix opens the app's page in Settings instead.
 */
private class AlwaysAuthorizationAsker(private val onFinished: () -> Unit) {

    private val manager = CLLocationManager()
    private val delegate = Delegate()

    /** Whether "While Using" was just asked for, to follow up with "Always" once it's granted. */
    private var upgradeWhenAllowed = false

    init {
        manager.delegate = delegate
    }

    fun request(ask: LocationAccessAsk) {
        val status = manager.authorizationStatus

        when {
            status == kCLAuthorizationStatusNotDetermined -> {
                upgradeWhenAllowed = true
                manager.requestWhenInUseAuthorization()
            }

            status == kCLAuthorizationStatusAuthorizedWhenInUse && ask == LocationAccessAsk.FirstTime -> {
                manager.requestAlwaysAuthorization()
                // iOS answers only if the status changes; the next foreground reads it either way.
                onFinished()
            }

            else -> openAppSettings()
        }
    }

    private fun openAppSettings() {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return onFinished()
        UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any>(), completionHandler = null)
        onFinished()
    }

    private inner class Delegate : NSObject(), CLLocationManagerDelegateProtocol {

        /** Also called once when the manager is created, which no request is waiting on. */
        override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
            if (!upgradeWhenAllowed) return
            if (manager.authorizationStatus == kCLAuthorizationStatusNotDetermined) return

            upgradeWhenAllowed = false
            if (manager.authorizationStatus == kCLAuthorizationStatusAuthorizedWhenInUse) {
                manager.requestAlwaysAuthorization()
            }
            onFinished()
        }
    }
}
