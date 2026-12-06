package com.radami.migrainewatch

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intended
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.espresso.intent.matcher.IntentMatchers.hasData
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.work.testing.WorkManagerTestInitHelper
import com.radami.migrainewatch.data.preferences.LocationData
import com.radami.migrainewatch.data.preferences.LocationSource
import com.radami.migrainewatch.data.preferences.UserPreferences
import com.radami.migrainewatch.data.remote.mock.MockDataInterceptor
import com.radami.migrainewatch.domain.AlertPhase
import com.radami.migrainewatch.domain.AlertWindow
import com.radami.migrainewatch.domain.PressureDirection
import com.radami.migrainewatch.notifications.AlertNotifier
import com.radami.migrainewatch.testing.DeviceControl
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId
import javax.inject.Inject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

/**
 * Where the app meets the rest of the phone: a warning in the real notification shade, and the
 * privacy policy opening in the browser.
 */
@HiltAndroidTest
class SystemSurfacesTest {

    private companion object {
        const val PLACE = "Berlin, Germany"
        val HOME = LocationData(
            source = LocationSource.MANUAL,
            lat = 52.52,
            lon = 13.41,
            name = PLACE,
            timezone = "Europe/Berlin"
        )

        /** What Settings links to; Play checks the policy is reachable from inside the app. */
        const val PRIVACY_POLICY_URL = "https://migrainewatch.radami.fyi/privacy"

        /** Screens settle late: fetches go through OkHttp and Room, and screens animate in. */
        const val UI_TIMEOUT_MILLIS = 10_000L

        /** The shade is another app; posting and drawing a notification takes a moment. */
        const val SHADE_TIMEOUT_MILLIS = 10_000L
    }

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createEmptyComposeRule()

    @Inject lateinit var userPreferences: UserPreferences
    @Inject lateinit var alertNotifier: AlertNotifier

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val device: UiDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setup() {
        hiltRule.inject()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        MockDataInterceptor.currentScenario = MockDataInterceptor.Scenario.TWO_EVENTS
        DeviceControl(context).grantNotifications()

        runBlocking {
            userPreferences.saveLocation(HOME)
            userPreferences.setOnboardingComplete(true)
            userPreferences.setNotificationPermissionRequested(true)
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        device.pressHome()
    }

    private fun awaitNode(matcher: SemanticsMatcher) {
        composeTestRule.waitUntil(UI_TIMEOUT_MILLIS) {
            composeTestRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /**
     * A warning reaches the real shade naming its place before its timing, and tapping it
     * opens the app on Pressure.
     */
    @Test
    fun aWarningInTheShadeNamesItsPlaceAndOpensPressure() {
        val now = Clock.System.now()
        val alert = AlertWindow(start = now + 6.hours, end = now + 20.hours, delta = 9f, direction = PressureDirection.DROP)

        assertTrue(alertNotifier.notify(alert, AlertPhase.AHEAD, ZoneId.of("Europe/Berlin"), PLACE))

        device.openNotification()
        val warning = device.wait(Until.findObject(By.textStartsWith("$PLACE · ")), SHADE_TIMEOUT_MILLIS)
        assertNotNull("The warning, naming $PLACE, is not in the shade", warning)

        warning.click()
        awaitNode(hasContentDescription("Time range 7 days"))
    }

    @Test
    fun thePrivacyPolicyOpensFromSettings() {
        Intents.init()
        try {
            // Answered here, so the test doesn't depend on a browser or the network.
            val opensPolicy = allOf(hasAction(Intent.ACTION_VIEW), hasData(Uri.parse(PRIVACY_POLICY_URL)))
            intending(opensPolicy).respondWith(Instrumentation.ActivityResult(Activity.RESULT_OK, null))

            scenario = ActivityScenario.launch(MainActivity::class.java)
            awaitNode(hasContentDescription("Location"))
            composeTestRule.onNodeWithContentDescription("Settings screen", useUnmergedTree = true).performClick()

            awaitNode(hasScrollToIndexAction())
            composeTestRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Privacy policy"))
            composeTestRule.onNodeWithText("Privacy policy").performClick()

            intended(opensPolicy)
        } finally {
            Intents.release()
        }
    }
}
