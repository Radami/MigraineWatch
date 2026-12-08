package com.radami.migrainewatch.ui.screens.settings

import androidx.compose.ui.unit.Dp
import com.radami.migrainewatch.ui.components.LocationHeader
import com.radami.migrainewatch.ui.components.LocationProblemCard
import com.radami.migrainewatch.ui.components.LocationStatusDisplay
import com.radami.migrainewatch.ui.components.ProblemCard
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.radami.migrainewatch.ui.AppInfo
import com.radami.migrainewatch.ui.BuildType
import com.radami.migrainewatch.ui.LocalUiDependencies
import com.radami.migrainewatch.ui.UiDependencies
import com.radami.migrainewatch.ui.components.SectionHeading
import com.radami.migrainewatch.data.preferences.AlertSensitivity
import com.radami.migrainewatch.notifications.NotificationPermissionState
import com.radami.migrainewatch.ui.platform.rememberNotificationPermissionRequest
import com.radami.migrainewatch.ui.platform.rememberOpenNotificationSettings
import com.radami.migrainewatch.ui.platform.systemName
import com.radami.migrainewatch.ui.theme.BrandTerracottaLight
import com.radami.migrainewatch.ui.theme.FAINT_ALPHA
import com.radami.migrainewatch.ui.theme.SECONDARY_ALPHA
import com.radami.migrainewatch.ui.theme.SUPPORTING_ALPHA
import com.radami.migrainewatch.ui.theme.FAB_CLEARANCE
import com.radami.migrainewatch.ui.theme.ITEM_SPACING
import com.radami.migrainewatch.ui.theme.SCREEN_EDGE_PADDING

/**
 * @param bottomBarClearance how far the bottom bar reaches over the foot of this tab; the list
 *   leaves that much room under its last item.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onChangeLocation: () -> Unit,
    onShowIntro: () -> Unit,
    bottomBarClearance: Dp,
    dependencies: UiDependencies = LocalUiDependencies.current,
    viewModel: SettingsViewModel = viewModel { SettingsViewModel.create(dependencies) }
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val appInfo = dependencies.appInfo

    // Re-read on every resume since permission can change in the background. Kept at the screen
    // root, not inside a LazyColumn item, which would be disposed once scrolled out of view.
    LifecycleResumeEffect(Unit) {
        viewModel.refreshPermissionState()
        onPauseOrDispose { }
    }

    if (appInfo.buildType == BuildType.DEBUG) {
        // Collected at the screen root so scrolling the debug section out of view doesn't drop it.
        LaunchedEffect(Unit) {
            viewModel.debugMessages.collect { message ->
                // Newest outcome replaces the old one rather than queueing.
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(message, duration = SnackbarDuration.Short)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        SettingsList(viewModel, appInfo, onChangeLocation, onShowIntro, bottomBarClearance)

        // Above the bar, which sits over the foot of this screen.
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomBarClearance)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingsList(
    viewModel: SettingsViewModel,
    appInfo: AppInfo,
    onChangeLocation: () -> Unit,
    onShowIntro: () -> Unit,
    bottomBarClearance: Dp
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = SCREEN_EDGE_PADDING,
            top = SCREEN_EDGE_PADDING,
            end = SCREEN_EDGE_PADDING,
            // The last item, the forecast's age or the app's details, stays clear of the FAB
            // and of the bar it sits on.
            bottom = FAB_CLEARANCE + bottomBarClearance
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Column {
                Text(
                    text = buildAnnotatedString {
                        withStyle(style = SpanStyle(color = MaterialTheme.colorScheme.onSurface)) {
                            append("Migraine")
                        }
                        withStyle(style = SpanStyle(color = BrandTerracottaLight)) {
                            append("Watch")
                        }
                    },
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold
                    )
                )
                Text(
                    state.historySummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SUPPORTING_ALPHA)
                )
            }
        }

        item {
            SettingsSectionHeading("Alert sensitivity")
        }
        item {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                Text(
                    // "Changes", not "drops": rises are alerted on too.
                    "Receive alerts when pressure changes by this amount within 24 hours.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SECONDARY_ALPHA)
                )
                Text(
                    "${state.alertSensitivity.thresholdHpa.toInt()} hPa",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 8.dp)
                )
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    AlertSensitivity.entries.forEachIndexed { index, sensitivity ->
                        SegmentedButton(
                            selected = sensitivity == state.alertSensitivity,
                            onClick = { viewModel.setAlertSensitivity(sensitivity) },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = AlertSensitivity.entries.size
                            ),
                            modifier = Modifier.semantics {
                                contentDescription = "Alert sensitivity ${sensitivity.label}"
                            }
                        ) {
                            Text(sensitivity.label)
                        }
                    }
                }
            }
        }

        item { HorizontalDivider() }
        // Where the warnings are for, and whether that keeps up with the user.
        item { SettingsSectionHeading("Location") }
        item {
            // Spaced as on Today and Pressure. With no problem the card draws nothing, and
            // takes no gap either.
            Column(verticalArrangement = Arrangement.spacedBy(ITEM_SPACING)) {
                // Every state here; the other screens show only a problem.
                LocationHeader(
                    location = state.location,
                    onChangeLocation = onChangeLocation,
                    status = LocationStatusDisplay.Always
                )

                // Following the user is what they chose; say plainly when the system stops it.
                LocationProblemCard(state.location)
            }
        }

        item { HorizontalDivider() }
        item { SettingsSectionHeading("Notifications") }
        item {
            val requestPermission = rememberNotificationPermissionRequest(
                onFinished = viewModel::onPermissionRequestFinished
            )
            val openNotificationSettings = rememberOpenNotificationSettings()

            SettingsRow(
                // "Change", not "drop": rises are alerted on too.
                title = "Pressure change alerts",
                subtitle = "Notify when a change crosses your threshold",
                trailing = {
                    Switch(
                        // Delivery, not intent: never claims alerts are on while the system is
                        // dropping them.
                        checked = state.alertsDelivering,
                        onCheckedChange = { enabled ->
                            viewModel.setNotificationsEnabled(enabled)

                            // Turning it on is the moment the user has a reason to say yes.
                            if (enabled && state.permission == NotificationPermissionState.REQUESTABLE) {
                                requestPermission()
                            }
                        },
                        modifier = Modifier.semantics {
                            contentDescription = "Pressure change alerts toggle"
                        }
                    )
                }
            )

            // Wanted but undeliverable. Without this the switch simply reads off and the user
            // has nothing to act on.
            if (state.alertsBlocked) {
                NotificationBlockedWarning(
                    permission = state.permission,
                    onRequestPermission = requestPermission,
                    onOpenSystemSettings = openNotificationSettings
                )
            }
        }

        item { HorizontalDivider() }

        // Two links share a line: the intro again, for anyone who skipped it, and the privacy
        // policy, which Google Play requires to be reachable from inside the app.
        item {
            val uriHandler = LocalUriHandler.current
            Row(horizontalArrangement = Arrangement.spacedBy(ITEM_SPACING)) {
                // Each centered in its half, so the pair reads as two buttons, not a ragged list.
                SettingsRow(
                    title = "How it works",
                    trailing = null,
                    onClick = onShowIntro,
                    textAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f)
                )
                SettingsRow(
                    title = "Privacy policy",
                    trailing = null,
                    onClick = { uriHandler.openUri(PRIVACY_POLICY_URL) },
                    textAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (appInfo.buildType == BuildType.DEBUG) {
            item { HorizontalDivider() }
            item { SettingsSectionHeading("Debug") }
            item {
                // Drives the alert pipeline over whatever forecast is loaded; mock data already
                // covers every sensitivity preset, so no setup is needed.
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    // Short labels and tight padding so the three fit one row; the full action
                    // is spelled out in each content description. FlowRow rather than Row so
                    // they wrap instead of clipping at large font scales.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(DEBUG_ACTION_SPACING)) {
                        TextButton(
                            onClick = viewModel::runAlertCheckNow,
                            contentPadding = DebugActionPadding,
                            modifier = Modifier.semantics {
                                contentDescription = "Run alert check now"
                            }
                        ) {
                            Text("Run check")
                        }
                        // Bypasses the 12-hour lead time; the only way to see the tray without
                        // waiting out an event.
                        TextButton(
                            onClick = viewModel::previewNextAlert,
                            contentPadding = DebugActionPadding,
                            modifier = Modifier.semantics {
                                contentDescription = "Send next alert now"
                            }
                        ) {
                            Text("Send alert")
                        }
                        // Makes already-announced events announceable again.
                        TextButton(
                            onClick = viewModel::clearNotificationHistory,
                            contentPadding = DebugActionPadding,
                            modifier = Modifier.semantics {
                                contentDescription = "Clear alert history"
                            }
                        ) {
                            Text("Clear history")
                        }
                    }
                }
            }
        }
        item { HorizontalDivider() }

        item {
            Text(
                // The data's source credited beside the version, in one quiet line.
                "Weather source: $WEATHER_SOURCE · v${appInfo.version}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = FAINT_ALPHA),
                modifier = Modifier.padding(top = 16.dp)
            )
        }
    }
}

/** Where the forecast comes from, credited at the foot of the page. */
private const val WEATHER_SOURCE = "Open-Meteo"

/** The published copy of docs/privacy.html. */
private const val PRIVACY_POLICY_URL = "https://migrainewatch.radami.fyi/privacy"

// The debug actions sit tighter than a normal button row: three of them have to share one
// line, and default text-button padding alone pushes the last one onto a second row.
private val DEBUG_ACTION_SPACING = 0.dp
private val DebugActionPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)

/** Top space a heading needs here since Settings has no cards to open a gap against. */
private val SECTION_HEADING_TOP_SPACE = 8.dp

/** [SectionHeading] with the space Settings needs above it. */
@Composable
private fun SettingsSectionHeading(title: String) {
    SectionHeading(title, modifier = Modifier.padding(top = SECTION_HEADING_TOP_SPACE))
}

@Composable
private fun SettingsRow(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)?,
    onClick: (() -> Unit)? = null,
    textAlignment: Alignment.Horizontal = Alignment.Start,
    modifier: Modifier = Modifier
) {
    val rowSemantics = if (onClick != null) {
        // Read as one: the title, then the subtitle if there is one.
        val description = subtitle?.let { "$title: $it" } ?: title
        Modifier.semantics { contentDescription = description }
    } else {
        Modifier
    }

    Surface(
        onClick = onClick ?: {},
        enabled = onClick != null,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = rowSemantics
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), horizontalAlignment = textAlignment) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                subtitle?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = SECONDARY_ALPHA)
                    )
                }
            }
            trailing?.invoke()
        }
    }
}

// Presentation of the sensitivity presets lives here rather than on the enum, so the
// preferences layer stays free of user-facing copy.
private val AlertSensitivity.label: String
    get() = when (this) {
        AlertSensitivity.HIGH -> "High"
        AlertSensitivity.MEDIUM -> "Medium"
        AlertSensitivity.LOW -> "Low"
    }

/**
 * Explains why alerts the user asked for are not arriving, and offers the one action that can
 * fix it: the system's prompt while it will still show, the system settings screen once it
 * won't.
 */
@Composable
private fun NotificationBlockedWarning(
    permission: NotificationPermissionState,
    onRequestPermission: () -> Unit,
    onOpenSystemSettings: () -> Unit
) {
    val requestable = permission == NotificationPermissionState.REQUESTABLE
    val message = when {
        requestable -> "Alerts need notification permission before they can reach you."
        else -> "$systemName is blocking these alerts. Turn notifications on in system settings."
    }
    val actionLabel = if (requestable) "Allow" else "Open settings"

    ProblemCard(
        message = message,
        actionLabel = actionLabel,
        actionDescription = "$actionLabel notifications",
        onAction = if (requestable) onRequestPermission else onOpenSystemSettings
    )
}
