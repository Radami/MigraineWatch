package com.radami.migrainewatch.ui.platform

import androidx.compose.runtime.Composable

/** Whether the user is being asked for background location for the first time. */
enum class LocationAccessAsk {

    /** The first time: the system's own prompt can still be shown. */
    FirstTime,

    /** A later fix from the header: the system may refuse to ask again, so Settings may open. */
    Again
}

/**
 * Remembers an action that gets the app as close to following the device as the user allows:
 * turns location on, asks for it, then for background access, or opens the app's page in
 * Settings once the system won't ask any more. [onFinished] is called when control comes back.
 */
@Composable
expect fun rememberLocationAccessRequest(onFinished: () -> Unit): (LocationAccessAsk) -> Unit

/**
 * The system's own name for the option that allows background location, so the explanation
 * matches what the user will see: "Allow all the time" on Android, in their language.
 */
@Composable
expect fun backgroundLocationOptionLabel(): String
