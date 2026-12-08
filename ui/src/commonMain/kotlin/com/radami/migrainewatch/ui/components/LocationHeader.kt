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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radami.migrainewatch.coroutines.catchingFailures
import com.radami.migrainewatch.data.location.LocationTracking
import com.radami.migrainewatch.data.location.LocationUpkeepTrigger
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.format.formatLastLocationChange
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

/** Between the place's name and the status line under it, which belongs to the name. */
private val STATUS_LINE_GAP = 4.dp

/** Drops the line height's extra space above the first line and below the last. */
private val TRIMMED_LINE = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.Both
)

/** Play wants the disclosure to say where the data goes, not only what it's for. */
private const val LOCATION_SHARING =
    "Your location is sent to Open-Meteo for the forecast, and to your phone's geocoder to name the place."

/** When [LocationHeader] shows, under the name, how the location keeps up. */
enum class LocationStatusDisplay {

    /**
     * Every state, red when there is a problem, and the last location change under it:
     * Settings, where the user looks for it.
     */
    Always,

    /** Only a problem the user can fix, without the time. Otherwise just the place's name. */
    ProblemsOnly
}

/**
 * The saved location's name, which opens the place picker, and under it how the location
 * keeps up, as [status] says. Shown on every screen that shows a forecast, so the user can
 * always tell which place it is for.
 *
 * @param status Settings shows every state; Today and Pressure only a problem.
 * @param chipModifier for the name's chip; tests find the header by it.
 * @param modifier for the whole header, name and status line together.
 */
@Composable
fun LocationHeader(
    location: LocationData,
    onChangeLocation: () -> Unit,
    status: LocationStatusDisplay,
    chipModifier: Modifier = Modifier,
    modifier: Modifier = Modifier
) {
    if (location.name.isEmpty()) return

    Column(modifier = modifier) {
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
            modifier = chipModifier.layoutAtDrawnHeight()
        )
        LocationStatusLine(location, status)
    }
}

/**
 * Lays the chip out at its drawn height, so the screen's spacing starts at its outline, as it
 * does at a card's edge. Material grows a chip to a 48 dp touch area; that area still takes
 * taps, reaching into the space around the chip instead of adding to it.
 */
private fun Modifier.layoutAtDrawnHeight(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val drawnHeight = AssistChipDefaults.Height.roundToPx()
    val overhang = ((placeable.height - drawnHeight) / 2).coerceAtLeast(0)

    layout(placeable.width, placeable.height - 2 * overhang) {
        placeable.place(0, -overhang)
    }
}

/**
 * How the location is kept up to date, read live. A problem the user can fix is drawn as a
 * warning, and tapping it explains and offers the fix.
 */
@Composable
private fun LocationStatusLine(location: LocationData, status: LocationStatusDisplay) {
    // Read even while hidden, so a problem shows as soon as the screen comes back.
    val tracking by rememberLiveTracking()
    val startFix = rememberLocationFix(location, tracking)

    val needsAttention = tracking.needsAttention(location)
    if (status == LocationStatusDisplay.ProblemsOnly && !needsAttention) return

    // Trimmed to the letters, so the gap below matches the gap between cards.
    val style = MaterialTheme.typography.bodySmall.copy(lineHeightStyle = TRIMMED_LINE)
    val secondary = MaterialTheme.colorScheme.onSurface.copy(alpha = SECONDARY_ALPHA)

    Text(
        text = formatLocationStatus(location, tracking),
        style = style,
        color = if (needsAttention) MaterialTheme.colorScheme.error else secondary,
        // The gap stays outside the tap area: only the words start the fix.
        modifier = if (needsAttention) {
            Modifier.padding(top = STATUS_LINE_GAP).clickable(role = Role.Button) { startFix() }
        } else {
            Modifier.padding(top = STATUS_LINE_GAP)
        }
    )

    // The time goes on a line of its own, so a narrow screen never breaks it mid-phrase.
    if (status != LocationStatusDisplay.Always) return
    val lastChange = formatLastLocationChange(location) ?: return

    Text(
        text = lastChange,
        style = style,
        color = secondary,
        modifier = Modifier.padding(top = STATUS_LINE_GAP)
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

        // Following never gets here: needsAttention above rules it out. Named anyway, so a
        // state added later has to be placed here rather than falling into this message.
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
