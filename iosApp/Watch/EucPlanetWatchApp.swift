import SwiftUI

/// EUC Planet on the Apple Watch: the wheel's dial and buttons from the
/// phone app, as the Wear OS app is on Android (IosWatchBridge sends it).
@main
struct EucPlanetWatchApp: App {
    @StateObject private var model = WatchModel()

    var body: some Scene {
        WindowGroup {
            WatchRootView(model: model)
        }
    }
}
