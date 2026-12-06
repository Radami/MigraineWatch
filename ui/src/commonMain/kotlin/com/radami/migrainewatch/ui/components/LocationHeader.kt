package com.radami.migrainewatch.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radami.migrainewatch.coroutines.catchingFailures
import com.radami.migrainewatch.data.location.LocationTracking
import com.radami.migrainewatch.data.location.LocationUpkeepTrigger
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.format.formatLocationStatus
import com.radami.migrainewatch.format.needsAttention
import com.radami.migrainewatch.logging.Logger
import com.radami.migrainewatch.ui.LocalUiDependencies
import com.radami.migrainewatch.ui.platform.LocationAccessAsk
import com.radami.migrainewatch.ui.platform.backgroundLocationOptionLabel
import com.radami.migrainewatch.ui.platform.rememberLocationAccessRequest
import com.radami.migrainewatch.ui.theme.SECONDARY_ALPHA
import kotlinx.coroutines.launch

private const val TAG = "LocationHeader"

private const val NOT_NOW = "Not now"
private const val CONTINUE = "Continue"
private const val ALLOW = "Allow"
private const val TURN_ON = "Turn on"

/** Play wants the disclosure to say where the data goes, not only what it's for. */
private const val LOCATION_SHARING =
    "Your location is sent to Open-Meteo for the forecast, and to your phone's geocoder to name the place."

/**
 * The saved location's name, which opens the place picker, and under it how the location is
 * kept up to date. Shown on every screen that shows a forecast, so the user can always tell
 * which place it is for.
 *
 * @param chipModifier for the name's chip; tests find the header by it.
 */
@Composable
fun LocationHeader(
    location: LocationData,
    onChangeLocation: () -> Unit,
    chipModifier: Modifier = Modifier
) {
    if (location.name.isEmpty()) return

    Column {
        AssistChip(
            onClick = onChangeLocation,
            label = { Text(location.name) },
            leadingIcon = {
                Icon(
                    Icons.Default.LocationOn,
                    contentDescription = null,
                    modifier = Modifier.size(AssistChipDefaults.IconSize)
                )
            },
            colors = AssistChipDefaults.assistChipColors(
                labelColor = MaterialTheme.colorScheme.primary,
                leadingIconContentColor = MaterialTheme.colorScheme.primary
            ),
            modifier = chipModifier.padding(vertical = 4.dp)
        )
        LocationStatusLine(location)
    }
}

/**
 * How the location is kept up to date, read live. A problem the user can fix is drawn as a
 * warning, and tapping it explains and offers the fix.
 */
@Composable
fun LocationStatusLine(location: LocationData, modifier: Modifier = Modifier) {
    val tracking by rememberLiveTracking()
    val startFix = rememberLocationFix(location, tracking)

    val needsAttention = tracking.needsAttention(location)
    Text(
        text = formatLocationStatus(location, tracking),
        style = MaterialTheme.typography.bodySmall,
        color = if (needsAttention) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = SECONDARY_ALPHA)
        },
        modifier = if (needsAttention) {
            modifier.clickable(role = Role.Button) { startFix() }
        } else {
            modifier
        }
    )
}

/**
 * Says plainly, in Settings, that the app can't follow the user, what that means for their
 * warnings, and offers the fix. Shown only while "use my location" is chosen and the system
 * stops it; this, not a notification, is how the user learns of it, so it is never nagging.
 */
@Composable
fun LocationProblemCard(location: LocationData) {
    val tracking by rememberLiveTracking()
    val startFix = rememberLocationFix(location, tracking)

    if (!tracking.needsAttention(location)) return

    val (message, actionLabel) = when (tracking) {
        LocationTracking.Off ->
            "Location is off, so warnings stay for ${location.name}, wherever you go." to TURN_ON

        LocationTracking.WhileOpen, LocationTracking.Following ->
            "Your location only updates when you open the app. Warnings may be for " +
                "${location.name} after you travel." to ALLOW
    }

    ProblemCard(
        message = message,
        actionLabel = actionLabel,
        actionDescription = "$actionLabel location",
        onAction = startFix
    )
}

/**
 * The tracking, read again each time the screen comes back. A system prompt pauses the screen,
 * so its answer shows as soon as it closes, whoever asked.
 */
@Composable
private fun rememberLiveTracking(): State<LocationTracking> {
    val upkeep = LocalUiDependencies.current.locationUpkeep

    LifecycleResumeEffect(upkeep) {
        upkeep.refreshTracking()
        onPauseOrDispose { }
    }

    return upkeep.tracking.collectAsStateWithLifecycle()
}

/**
 * Remembers the fix for a location the app can't follow: the explanation first, which Google
 * Play requires before the request, then the request itself. Once control comes back the
 * permission is read again, and the app follows if it now may.
 *
 * @return starts the fix; the explanation is shown from here while it runs.
 */
@Composable
private fun rememberLocationFix(location: LocationData, tracking: LocationTracking): () -> Unit {
    val upkeep = LocalUiDependencies.current.locationUpkeep
    val scope = rememberCoroutineScope()
    var explaining by remember { mutableStateOf(false) }

    val requestAccess = rememberLocationAccessRequest(
        onFinished = {
            scope.launch {
                catchingFailures { upkeep.run(LocationUpkeepTrigger.AppOpened) }
                    .onFailure { Logger.e(TAG, "Location upkeep failed", it) }
            }
        }
    )

    if (explaining) {
        LocationAccessDialog(
            tracking = tracking,
            placeName = location.name,
            onContinue = {
                explaining = false
                requestAccess(LocationAccessAsk.Again)
            },
            onDismiss = { explaining = false }
        )
    }

    return { explaining = true }
}

/**
 * Why the app wants background location, before the system is asked. On Android 11 and later
 * Google Play requires this: shown before the request, saying the location is used while the
 * app is closed, and naming the option to pick.
 *
 * Location turned off altogether gets its own wording: the place warnings are still for.
 */
@Composable
fun LocationAccessDialog(
    tracking: LocationTracking,
    placeName: String,
    onContinue: () -> Unit,
    onDismiss: () -> Unit
) {
    val optionLabel = backgroundLocationOptionLabel()
    val (title, body) = when (tracking) {
        LocationTracking.Off ->
            "Location is off" to
                "MigraineWatch can't read your location, so warnings stay for $placeName. " +
                "Allow location, then choose \"$optionLabel\", so it can check your approximate " +
                "location in the background, even when the app is closed, and keep them right " +
                "when you travel."

        LocationTracking.WhileOpen, LocationTracking.Following ->
            "Keep warnings right when you travel" to
                "MigraineWatch checks your approximate location in the background, even when " +
                "the app is closed, so warnings are for where you are. " +
                "On the next screen, choose \"$optionLabel\"."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text("$body\n\n$LOCATION_SHARING") },
        confirmButton = { TextButton(onClick = onContinue) { Text(CONTINUE) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(NOT_NOW) } }
    )
}
