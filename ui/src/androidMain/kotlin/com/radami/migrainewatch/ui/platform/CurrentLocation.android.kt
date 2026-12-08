package com.radami.migrainewatch.ui.platform

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.radami.migrainewatch.data.location.DevicePosition
import com.radami.migrainewatch.ui.LocalUiDependencies
import kotlinx.coroutines.launch

/** Coarse is enough to pick a forecast, and asks the user for less. */
private const val LOCATION_PERMISSION = Manifest.permission.ACCESS_COARSE_LOCATION

/**
 * Asks for the permission when it's missing, then reads one fix through the app's
 * `DeviceLocation`, the same read every app open makes: a recent fix at once, or a fresh one
 * within a few seconds, falling back to the last one the system holds.
 */
@Composable
actual fun rememberCurrentLocationRequest(onResult: (DevicePosition?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val deviceLocation = LocalUiDependencies.current.deviceLocation
    val scope = rememberCoroutineScope()
    val result by rememberUpdatedState(onResult)

    // The read can outlast a recomposition, so it answers through the latest callback.
    val readPosition = { scope.launch { result(deviceLocation.read()) } }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            result(null)
            return@rememberLauncherForActivityResult
        }

        readPosition()
    }

    return {
        if (context.hasLocationPermission()) readPosition() else launcher.launch(LOCATION_PERMISSION)
    }
}

private fun Context.hasLocationPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, LOCATION_PERMISSION) == PackageManager.PERMISSION_GRANTED
