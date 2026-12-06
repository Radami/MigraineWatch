import Foundation
import UserNotifications

/// Lets UI tests start each flow as a new install would, without reinstalling the app.
///
/// A UI test can reset the system's permissions but not the app's own files, so it passes
/// `launchArgument` and the app clears them before anything reads them. Debug builds only:
/// a release build ignores the argument.
enum FreshStart {

    /// The launch argument UI tests pass; MigraineWatchUITests uses the same string.
    static let launchArgument = "--fresh-start"

    /// Deletes the settings, the database and any queued warnings, if the launch asked for it.
    /// Call before the app graph is made: the graph opens those files and keeps them open.
    static func clearIfAsked() {
        #if DEBUG
        guard ProcessInfo.processInfo.arguments.contains(launchArgument) else { return }

        clearApplicationSupport()
        UNUserNotificationCenter.current().removeAllPendingNotificationRequests()
        #endif
    }

    /// Where the app graph keeps everything it stores, so emptying it is a new install's state.
    private static func clearApplicationSupport() {
        let files = FileManager.default
        guard let folder = files.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else { return }
        guard let contents = try? files.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil) else { return }

        // A file that can't be removed fails the test that relies on it, which says more than a crash here.
        for item in contents {
            try? files.removeItem(at: item)
        }
    }
}
