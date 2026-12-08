import CoreLocation
import XCTest

/// "Use my location" against the real iOS: its own permission alerts, the upgrade to "Always",
/// and Core Location reporting where the device is when the app comes back.
///
/// The background wake itself can't be tested here: the simulator gives a significant-change
/// subscription the current position once, then never again, whether the position jumps or
/// travels a route. It needs a real iPhone.
///
/// Each test starts as a new install: location permission reset, the app's files cleared.
/// Notification permission can't be reset from a test, so its alert is answered when it shows.
/// The forecast comes from Open-Meteo itself, so the simulator needs the network.
final class LocationFollowingUITests: XCTestCase {

    /// Must match `FreshStart.launchArgument` in the app.
    private static let freshStartArgument = "--fresh-start"

    private static let springboardBundleId = "com.apple.springboard"
    private static let settingsAppBundleId = "com.apple.Preferences"

    /// Labels in the app's own screens.
    private enum AppText {
        static let skipIntro = "Skip"
        static let allowLocation = "Allow location"
        static let disclosureTitle = "Keep warnings right when you travel"
        static let continueButton = "Continue"
        static let settingsTab = "Settings"
        static let following = "From your location"
        static let onlyWhileOpen = "only updates when you open the app"
    }

    /// Labels in iOS's alerts; the tests run on an English simulator.
    private enum SystemButton {
        static let allowWhileUsing = "Allow While Using App"
        static let changeToAlways = "Change to Always Allow"
        static let keepWhileUsing = "Keep Only While Using"
        static let allowNotifications = "Allow"
    }

    private enum Place {
        static let berlin = CLLocation(latitude: 52.52, longitude: 13.41)
        static let zurich = CLLocation(latitude: 47.37, longitude: 8.54)

        /// What the header shows once the app has named Zurich; the city's spelling varies.
        static let zurichCountry = "Switzerland"
    }

    /// Screens settle late: the forecast is fetched over the network, and screens animate in.
    private static let uiTimeout: TimeInterval = 15

    /// iOS's alerts belong to SpringBoard and can take a moment to come up.
    private static let alertTimeout: TimeInterval = 10

    /// A move goes through Core Location, Apple's geocoder and a forecast fetch.
    private static let moveTimeout: TimeInterval = 30

    /// How long to look for the notification alert, which shows only on the first run.
    private static let optionalAlertTimeout: TimeInterval = 3

    private let app = XCUIApplication()
    private let springboard = XCUIApplication(bundleIdentifier: springboardBundleId)

    override func setUpWithError() throws {
        continueAfterFailure = false

        // XCUIDevice.location is the simulator's own position, which iOS reports to the app.
        XCUIDevice.shared.location = XCUILocation(location: Place.berlin)

        // Ends the app if it runs, and asks again as on a new install.
        app.resetAuthorizationStatus(for: .location)
        app.launchArguments = [Self.freshStartArgument]
        app.launch()
    }

    // MARK: - Flows

    /// A new user allows location only while using the app. Settings says the app can't
    /// follow them, and its button leads, through the explanation, to iOS's Settings.
    func testSettingsOffersTheFixWhenOnlyAllowedWhileUsing() {
        onboardWithLocation(upgrade: SystemButton.keepWhileUsing)

        tap(app.buttons[AppText.settingsTab])
        waitFor(element(containing: AppText.onlyWhileOpen))

        tap(element(containing: AppText.allowLocation))
        waitFor(element(containing: AppText.disclosureTitle))
        tap(element(containing: AppText.continueButton))

        // iOS asks for "Always" once per install, so the fix is the app's page in Settings.
        let settingsApp = XCUIApplication(bundleIdentifier: Self.settingsAppBundleId)
        XCTAssertTrue(settingsApp.wait(for: .runningForeground, timeout: Self.alertTimeout), "iOS Settings did not open")
    }

    /// A new user allows location, then "Always" when the app explains why, and Settings
    /// says the app follows them.
    func testChoosingAlwaysFollowsTheDevice() {
        onboardWithLocation(upgrade: SystemButton.changeToAlways)

        tap(app.buttons[AppText.settingsTab])
        waitFor(element(containing: AppText.following))
    }

    /// The device moves far while the app is in the background. Opening it again reads the
    /// new position, and the app saves, names and shows the new place.
    func testAMoveIsShownWhenTheAppComesBack() {
        onboardWithLocation(upgrade: SystemButton.changeToAlways)
        tap(app.buttons[AppText.settingsTab])
        waitFor(element(containing: AppText.following))

        XCUIDevice.shared.press(.home)
        XCUIDevice.shared.location = XCUILocation(location: Place.zurich)
        app.activate()

        waitFor(element(containing: Place.zurichCountry), timeout: Self.moveTimeout)
    }

    // MARK: - Steps

    /// Past the intro, then onboarding with "Allow location", through every alert, to the explanation of why
    /// background access helps, answered with [upgrade] in iOS's upgrade alert.
    private func onboardWithLocation(upgrade: String) {
        // A fresh start opens on the intro, which the location step follows.
        tap(element(containing: AppText.skipIntro))
        tap(element(containing: AppText.allowLocation))
        answerSystemAlert(SystemButton.allowWhileUsing)

        // Only a simulator that never answered it shows this; reinstalling doesn't reset it.
        answerSystemAlertIfShown(SystemButton.allowNotifications)

        waitFor(element(containing: AppText.disclosureTitle))
        tap(element(containing: AppText.continueButton))
        answerSystemAlert(upgrade)
    }

    private func answerSystemAlert(_ label: String) {
        let button = springboard.buttons[label]
        XCTAssertTrue(button.waitForExistence(timeout: Self.alertTimeout), "iOS did not show \"\(label)\"")
        button.tap()
    }

    private func answerSystemAlertIfShown(_ label: String) {
        let button = springboard.buttons[label]
        guard button.waitForExistence(timeout: Self.optionalAlertTimeout) else { return }

        button.tap()
    }

    // MARK: - Queries

    /// Any element whose label holds [text]. Compose merges a node's texts into one label, so
    /// a label is often longer than the text a test looks for.
    private func element(containing text: String) -> XCUIElement {
        app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@", text))
            .firstMatch
    }

    private func waitFor(
        _ element: XCUIElement,
        timeout: TimeInterval = uiTimeout,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        XCTAssertTrue(element.waitForExistence(timeout: timeout), "Not on screen: \(element)", file: file, line: line)
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        waitFor(element, file: file, line: line)
        element.tap()
    }
}
