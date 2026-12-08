package com.radami.migrainewatch.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radami.migrainewatch.coroutines.catchingFailures
import com.radami.migrainewatch.data.location.LocationTracking
import com.radami.migrainewatch.data.location.LocationUpkeep
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.SettingsOrigin
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.logging.Logger
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

/** What the app needs before any screen: whether a place has been set, and that place's zone. */
class AppViewModel(
    private val userPreferences: UserPreferences,
    locationUpkeep: LocationUpkeep
) : ViewModel() {

    companion object {
        /** Keeps the settings flowing across a quick configuration change instead of restarting. */
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        private const val TAG = "AppViewModel"

        /** Builds it from the app's dependencies, the same way on every platform. */
        fun create(dependencies: UiDependencies) =
            AppViewModel(dependencies.userPreferences, dependencies.locationUpkeep)
    }

    /** Null until the settings load, so a returning user never sees onboarding flash first. */
    val onboardingComplete: StateFlow<Boolean?> = userPreferences.settings
        .map { it.onboardingComplete }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    /** The location's zone, for anything outside a screen that needs today's date there. */
    val locationZone: StateFlow<TimeZone> = userPreferences.settings
        .map { it.location.zone }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), LocationData().zone)

    /**
     * The place to name when asking for background location, or null when there's nothing to
     * ask. Asked once: right after "use my location" is picked, or on the next open for a user
     * who picked it before the app followed anyone. Never again after an answer; a later
     * problem shows in the header instead.
     */
    val backgroundLocationAsk: StateFlow<String?> = combine(userPreferences.settings, locationUpkeep.tracking) { settings, tracking ->
        val ask = settings.origin == SettingsOrigin.STORED &&
            settings.onboardingComplete &&
            settings.location.followsDevice &&
            !settings.backgroundLocationAsked &&
            tracking != LocationTracking.Following

        settings.location.name.takeIf { ask }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    /** Records the answer, whichever it was, so the question isn't put again. */
    fun onBackgroundLocationAnswered() {
        viewModelScope.launch {
            catchingFailures { userPreferences.setBackgroundLocationAsked() }
                .onFailure { Logger.e(TAG, "Could not record the background location answer", it) }
        }
    }
}
