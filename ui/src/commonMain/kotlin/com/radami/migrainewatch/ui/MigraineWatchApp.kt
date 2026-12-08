package com.radami.migrainewatch.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.radami.migrainewatch.coroutines.catchingFailures
import com.radami.migrainewatch.data.location.LocationTracking
import com.radami.migrainewatch.data.location.LocationUpkeep
import com.radami.migrainewatch.data.location.LocationUpkeepTrigger
import com.radami.migrainewatch.logging.Logger
import com.radami.migrainewatch.ui.components.LocationAccessDialog
import com.radami.migrainewatch.ui.navigation.AppNavigation
import com.radami.migrainewatch.ui.navigation.Screen
import com.radami.migrainewatch.ui.platform.LocationAccessAsk
import com.radami.migrainewatch.ui.platform.rememberLocationAccessRequest
import com.radami.migrainewatch.ui.theme.MigraineWatchTheme
import kotlinx.coroutines.launch

private const val TAG = "MigraineWatchApp"

/**
 * The whole app, the same on every platform: the theme, the dependencies every screen builds
 * from, and onboarding or the main tabs depending on whether a place has been set.
 *
 * @param openTab a tab to show on top of Today once, for a notification that opens the app on
 *   a different screen than usual.
 * @param onTabOpened called once [openTab] is shown, so a caller can clear the request.
 */
@Composable
fun MigraineWatchApp(dependencies: UiDependencies, openTab: Screen? = null, onTabOpened: () -> Unit = {}) {
    // The shared screens build their ViewModels from these.
    CompositionLocalProvider(LocalUiDependencies provides dependencies) {
        MigraineWatchTheme {
            AppContent(dependencies = dependencies, openTab = openTab, onTabOpened = onTabOpened)
        }
    }
}

@Composable
private fun AppContent(
    dependencies: UiDependencies,
    openTab: Screen?,
    onTabOpened: () -> Unit,
    viewModel: AppViewModel = viewModel { AppViewModel.create(dependencies) }
) {
    val onboardingComplete by viewModel.onboardingComplete.collectAsStateWithLifecycle()
    val locationZone by viewModel.locationZone.collectAsStateWithLifecycle()

    // Nothing to draw until the settings load: guessing would flash the wrong first screen.
    val complete = onboardingComplete ?: return

    // Remembered here, not in the prompt: the prompt leaves as soon as it's answered, while the
    // system's own request is still open. Android delivers its answer, and iOS keeps its prompt
    // up, only while the request that started it is still around.
    val requestAccess = rememberUpkeepingLocationAccessRequest(dependencies.locationUpkeep)

    val backgroundLocationAsk by viewModel.backgroundLocationAsk.collectAsStateWithLifecycle()
    backgroundLocationAsk?.let { placeName ->
        BackgroundLocationPrompt(
            placeName = placeName,
            onAnswered = viewModel::onBackgroundLocationAnswered,
            requestAccess = requestAccess
        )
    }

    // A first launch opens on the intro. "Change location" goes straight to Onboarding, so
    // only a user who has never set a place sees it.
    AppNavigation(
        startDestination = if (complete) Screen.Today.route else Screen.Intro.route,
        locationZone = locationZone,
        // A tab asked for mid-onboarding would land on a screen with no location to draw, so
        // it waits until there is an app to open.
        openTab = openTab.takeIf { complete },
        onTabOpened = onTabOpened
    )
}

/**
 * The system's request for location, then upkeep once control comes back, so the app follows
 * the device as soon as it may.
 */
@Composable
private fun rememberUpkeepingLocationAccessRequest(locationUpkeep: LocationUpkeep): (LocationAccessAsk) -> Unit {
    val scope = rememberCoroutineScope()

    return rememberLocationAccessRequest(
        onFinished = {
            scope.launch {
                catchingFailures { locationUpkeep.run(LocationUpkeepTrigger.AppOpened) }
                    .onFailure { Logger.e(TAG, "Location upkeep failed", it) }
            }
        }
    )
}

/**
 * The one-time question for background location, put before the system's own prompt. Either
 * answer is recorded; "Continue" then asks the system through [requestAccess].
 */
@Composable
private fun BackgroundLocationPrompt(
    placeName: String,
    onAnswered: () -> Unit,
    requestAccess: (LocationAccessAsk) -> Unit
) {
    LocationAccessDialog(
        tracking = LocationTracking.WhileOpen,
        placeName = placeName,
        onContinue = {
            onAnswered()
            requestAccess(LocationAccessAsk.FirstTime)
        },
        onDismiss = onAnswered
    )
}
