package com.radami.migrainewatch.ui.platform

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/** Coarse is enough to pick a forecast, and asks the user for less. */
private const val FOREGROUND = Manifest.permission.ACCESS_COARSE_LOCATION

/** Used only before Android 11 gives the system's own label. */
private const val FALLBACK_BACKGROUND_LABEL = "Allow all the time"

/** The scheme the app's page in Settings is addressed by. */
private const val PACKAGE_SCHEME = "package"

/**
 * On Android 11 and later the background request opens the app's location page in Settings
 * rather than a dialog. Once the user has refused enough times the system stops asking at all,
 * which shows as a refusal with no rationale to give; the app's page in Settings is then the
 * only way left.
 */
@Composable
actual fun rememberLocationAccessRequest(onFinished: () -> Unit): (LocationAccessAsk) -> Unit {
    val context = LocalContext.current
    val finished by rememberUpdatedState(onFinished)

    val openAppSettings = {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts(PACKAGE_SCHEME, context.packageName, null))
        )
        finished()
    }

    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted || context.mayAskAgain(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) finished() else openAppSettings()
    }

    // Background is only offered once the foreground permission is held.
    val askBackground = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            finished()
        }
    }

    val foreground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when {
            granted -> askBackground()
            context.mayAskAgain(FOREGROUND) -> finished()
            else -> openAppSettings()
        }
    }

    // The ask is iOS's concern. Android tells by itself whether it would still show its prompt.
    return { _ ->
        when {
            // A permission is no use while location is off for the whole phone.
            !context.isLocationOn() -> {
                context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                finished()
            }

            !context.isGranted(FOREGROUND) -> foreground.launch(FOREGROUND)
            else -> askBackground()
        }
    }
}

@Composable
actual fun backgroundLocationOptionLabel(): String {
    val context = LocalContext.current
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return FALLBACK_BACKGROUND_LABEL

    return context.packageManager.backgroundPermissionOptionLabel.toString()
}

private fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

private fun Context.isLocationOn(): Boolean =
    LocationManagerCompat.isLocationEnabled(getSystemService(LocationManager::class.java))

/** Whether the system would still show its own prompt for [permission] after a refusal. */
private fun Context.mayAskAgain(permission: String): Boolean {
    val activity = findActivity() ?: return false
    return ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
