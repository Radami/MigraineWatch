package com.radami.migrainewatch.ui.platform

import com.radami.migrainewatch.data.location.DevicePosition
import androidx.compose.runtime.Composable

/**
 * Remembers an action that asks for the location permission when the app doesn't have it yet,
 * then reads where the device is, once. [onResult] gets null when the user refuses or the device
 * has no position to give, so the screen can offer another way to pick a place.
 */
@Composable
expect fun rememberCurrentLocationRequest(onResult: (DevicePosition?) -> Unit): () -> Unit
