package com.radami.migrainewatch.location

import android.content.Context
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.hilt.work.HiltWorkerFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.radami.migrainewatch.MainActivity
import com.radami.migrainewatch.data.location.DevicePosition
import com.radami.migrainewatch.data.location.LocationFollower
import com.radami.migrainewatch.data.location.LocationUpkeep
import com.radami.migrainewatch.data.location.LocationUpkeepTrigger
import com.radami.migrainewatch.data.location.distanceMeters
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.LocationSource
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.data.remote.mock.MockDataInterceptor
import com.radami.migrainewatch.testing.DeviceControl
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runners.MethodSorters
import javax.inject.Inject
import kotlin.time.Clock

/**
 * "Use my location" against the real system: Android's own permission page, and Play
 * Services waking the app with a new position while no screen is open.
 *
 * The tests run in name order. A permission can be granted during a run but never taken back
 * (that kills the process), so the tests that need background access missing come first.
 */
@HiltAndroidTest
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class LocationFollowingTest {

    private companion object {
        val BERLIN = DevicePosition(52.52, 13.41)
        val ZURICH = DevicePosition(47.37, 8.54)

        /** Screens settle late: fetches go through OkHttp and Room, and screens animate in. */
        const val UI_TIMEOUT_MILLIS = 10_000L

        /** Android's permission page is another app, and can take a while to open. */
        const val SYSTEM_UI_TIMEOUT_MILLIS = 10_000L

        /** A wake goes through Play Services, a broadcast, WorkManager and a fetch. */
        const val WAKE_TIMEOUT_MILLIS = 30_000L

        /** The tag WorkManagerAlertQueue gives every queued warning. */
        const val ALERT_WORK_TAG = "alert_notification"

        /** Close enough to call a saved position the one faked; a move is 10 km. */
        const val SAME_PLACE_METERS = 1_000.0

        /** The system's own label for the option; tests run on English emulators. */
        const val ALLOW_ALL_THE_TIME = "Allow all the time"

        /** The package of Android's Settings app, where the app's own page opens. */
        const val SETTINGS_PACKAGE = "com.android.settings"

        const val DISCLOSURE_TITLE = "Keep warnings right when you travel"
        const val CONTINUE = "Continue"
    }

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // Launched by each test, so the preferences are in place before any ViewModel reads them.
    @get:Rule(order = 1)
    val composeTestRule = createEmptyComposeRule()

    @Inject lateinit var userPreferences: UserPreferences
    @Inject lateinit var dataStore: DataStore<Preferences>
    @Inject lateinit var upkeep: LocationUpkeep
    @Inject lateinit var follower: LocationFollower
    @Inject lateinit var workerFactory: HiltWorkerFactory

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val device: UiDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val deviceControl by lazy { DeviceControl(context) }

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setup() {
        hiltRule.inject()

        // The test application skips the app's own WorkManager setup. The Hilt factory is what
        // builds the location worker; the synchronous executor runs work as soon as it's queued.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setWorkerFactory(workerFactory)
                .setExecutor(SynchronousExecutor())
                .build()
        )
        MockDataInterceptor.currentScenario = MockDataInterceptor.Scenario.TWO_EVENTS

        // Every test starts from a fresh install's preferences; the store outlives each test.
        runBlocking { dataStore.edit { it.clear() } }
    }

    @After
    fun tearDown() {
        scenario?.close()
        follower.stop()
        deviceControl.stopFakingPosition()
        deviceControl.allowAskingForBackgroundLocation()
    }

    /** A user who chose their location and onboarded; [question] says if they were asked yet. */
    private fun seedFollowing(position: DevicePosition, question: BackgroundQuestion = BackgroundQuestion.Answered) = runBlocking {
        userPreferences.saveLocation(
            LocationData(
                source = LocationSource.GPS,
                lat = position.latitude,
                lon = position.longitude,
                name = "Berlin, Germany",
                since = Clock.System.now()
            )
        )
        userPreferences.setOnboardingComplete(true)
        userPreferences.setNotificationPermissionRequested(true)
        if (question == BackgroundQuestion.Answered) userPreferences.setBackgroundLocationAsked()
    }

    /** Whether the app already asked for background location, with its own explanation. */
    private enum class BackgroundQuestion { Answered, NotYet }

    /** Stops with the fix spelled out, rather than timing out on a screen that never comes. */
    private fun requireNoBackgroundLocation() {
        assertFalse(
            "Background location is already granted. Uninstall the sandbox app and run again.",
            deviceControl.hasBackgroundLocation()
        )
    }

    private fun launchApp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun awaitNode(matcher: SemanticsMatcher) {
        composeTestRule.waitUntil(UI_TIMEOUT_MILLIS) {
            composeTestRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Picks "Allow all the time" on Android's page, or just checks it is there, then returns. */
    private fun onSystemLocationPage(choose: SystemChoice) {
        val option = device.wait(Until.findObject(By.text(ALLOW_ALL_THE_TIME)), SYSTEM_UI_TIMEOUT_MILLIS)
        assertNotNull("Android's location page did not open", option)

        if (choose == SystemChoice.AllowAllTheTime) option.click()
        device.pressBack()
    }

    private enum class SystemChoice { AllowAllTheTime, Nothing }

    /** Waits for the saved location to be [position], or fails after [WAKE_TIMEOUT_MILLIS]. */
    private fun awaitSavedPosition(position: DevicePosition) = runBlocking {
        withTimeout(WAKE_TIMEOUT_MILLIS) {
            userPreferences.settings.first { settings ->
                val saved = DevicePosition(settings.location.lat, settings.location.lon)
                distanceMeters(saved, position) < SAME_PLACE_METERS
            }
        }
    }

    /**
     * The app can follow the user only while it is open. Settings says so, and its button
     * leads, through the explanation, to Android's page where the user can fix it.
     */
    @Test
    fun a_settingsOffersTheFixWhenTheAppCanOnlyFollowWhileOpen() {
        requireNoBackgroundLocation()
        seedFollowing(BERLIN)
        deviceControl.grantForegroundLocation()
        launchApp()

        composeTestRule.onNodeWithContentDescription("Settings screen", useUnmergedTree = true).performClick()
        awaitNode(hasText("only updates when you open the app", substring = true))

        composeTestRule.onNodeWithContentDescription("Allow location").performScrollTo().performClick()
        composeTestRule.onNodeWithText(DISCLOSURE_TITLE).assertExists()
        composeTestRule.onNodeWithText(CONTINUE).performClick()

        onSystemLocationPage(SystemChoice.Nothing)

        // Nothing was changed there, so the card stays.
        awaitNode(hasText("only updates when you open the app", substring = true))
    }

    /**
     * The system won't ask for background location again. "Continue" on the question the app
     * puts on open then leads to the app's page in Settings, the only way left. The question
     * closes before the system answers, so this checks the answer still arrives.
     */
    @Test
    fun aa_theQuestionOnOpenLeadsToSettingsWhenTheSystemWontAsk() {
        requireNoBackgroundLocation()
        seedFollowing(BERLIN, BackgroundQuestion.NotYet)
        deviceControl.grantForegroundLocation()
        deviceControl.refuseBackgroundLocationForGood()
        launchApp()

        awaitNode(hasText(DISCLOSURE_TITLE))
        composeTestRule.onNodeWithText(CONTINUE).performClick()

        val settingsOpened = device.wait(Until.hasObject(By.pkg(SETTINGS_PACKAGE)), SYSTEM_UI_TIMEOUT_MILLIS)
        assertTrue("The app's page in Settings did not open", settingsOpened)
        device.pressBack()
    }

    /**
     * A new user picks their location in onboarding, is asked for background access with the
     * explanation first, picks "Allow all the time", and Settings says the app follows them.
     */
    @Test
    fun b_choosingMyLocationAsksForBackgroundAccessAndFollows() {
        requireNoBackgroundLocation()
        deviceControl.grantForegroundLocation()
        deviceControl.grantNotifications()
        deviceControl.fakePosition(BERLIN)
        launchApp()

        // A fresh install opens on the intro; its own flow is covered by NavigationTest
        awaitNode(hasText("Skip"))
        composeTestRule.onNodeWithText("Skip").performClick()

        awaitNode(hasText("Allow location"))
        composeTestRule.onNodeWithText("Allow location").performClick()

        awaitNode(hasText(DISCLOSURE_TITLE))
        composeTestRule.onNodeWithText(CONTINUE).performClick()

        onSystemLocationPage(SystemChoice.AllowAllTheTime)

        composeTestRule.onNodeWithContentDescription("Settings screen", useUnmergedTree = true).performClick()
        awaitNode(hasText("From your location", substring = true))
        assertTrue(runBlocking { userPreferences.settings.first().backgroundLocationAsked })
    }

    /**
     * The phone moves while no screen is open: Play Services wakes the app through its
     * subscription, which saves the new place, fetches its forecast and rebuilds the warnings.
     */
    @Test
    fun c_aMoveWhileClosedIsSavedFetchedAndWarnedFor() {
        seedFollowing(BERLIN)
        deviceControl.grantBackgroundLocation()

        // A fresh subscription gets the current position at once. One left from an earlier
        // test would wait out its hour first.
        follower.stop()
        deviceControl.fakePosition(ZURICH)
        runBlocking { upkeep.run(LocationUpkeepTrigger.BackgroundRun) }

        val moved = awaitSavedPosition(ZURICH)
        assertTrue(moved.location.followsDevice)

        // Warnings are rebuilt for the new place: the mock forecast's events are queued.
        runBlocking {
            withTimeout(WAKE_TIMEOUT_MILLIS) {
                WorkManager.getInstance(context)
                    .getWorkInfosByTagFlow(ALERT_WORK_TAG)
                    .first { infos -> infos.any { it.state == WorkInfo.State.ENQUEUED } }
            }
        }
    }
}
