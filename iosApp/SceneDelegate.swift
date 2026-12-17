import UIKit
import Shared

// The screen. Apps built with the iOS 27 SDK must use scenes (Info.plist
// UIApplicationSceneManifest); without one the app ends at launch. iOS
// connects the scene only when the app comes to the front, never on a
// Bluetooth relaunch in the background, so AppDelegate starts the services
// and this attaches the shared Compose UI to them.
class SceneDelegate: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?

    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        guard let windowScene = scene as? UIWindowScene else { return }
        // EUC_HEADLESS (AppDelegate): the screen waits for its timer.
        AppDelegate.whenUiAllowed { [weak self] in self?.showUi(in: windowScene) }
        // A cold launch from a link brings the link here, not to openURLContexts.
        handle(connectionOptions.urlContexts)
        // The same for a tapped https://eucplanet.ried.no/share or /route link
        // (a universal link, docs/.well-known/apple-app-site-association).
        connectionOptions.userActivities.forEach(handleWeb)
    }

    // A universal link while the app runs, as Android's App Link.
    func scene(_ scene: UIScene, continue userActivity: NSUserActivity) {
        handleWeb(userActivity)
    }

    private func handleWeb(_ activity: NSUserActivity) {
        guard activity.activityType == NSUserActivityTypeBrowsingWeb,
              let url = activity.webpageURL?.absoluteString else { return }
        _ = IosLinks.shared.handleUrl(url: url)
    }

    // eucplanet:// links (Info.plist CFBundleURLTypes) while the app runs.
    func scene(_ scene: UIScene, openURLContexts URLContexts: Set<UIOpenURLContext>) {
        handle(URLContexts)
    }

    // The window and the shared Compose UI, once. MainViewController attaches
    // to the services already running.
    private func showUi(in windowScene: UIWindowScene) {
        guard window == nil else { return }
        let w = UIWindow(windowScene: windowScene)
        // Same as the launch screen colour, so there is no flash before the
        // first Compose frame.
        let dark = UIColor(red: 13.0 / 255.0, green: 13.0 / 255.0, blue: 13.0 / 255.0, alpha: 1.0)
        w.backgroundColor = dark
        let root = FullScreenHost(MainViewControllerKt.MainViewController())
        root.view.backgroundColor = dark
        w.rootViewController = root
        w.makeKeyAndVisible()
        window = w
    }

    // A tap on a weather widget, a crew pass link, or a share or route link
    // from the site's "Open in EUC Planet".
    private func handle(_ contexts: Set<UIOpenURLContext>) {
        for context in contexts {
            // Garmin Connect returning with the picked watches.
            if AppDelegate.garmin.handle(context.url) { continue }
            let url = context.url.absoluteString
            _ = IosWeatherWidgets.shared.handleUrl(url: url)
                || IosCrews.shared.handleUrl(url: url)
                || IosLinks.shared.handleUrl(url: url)
        }
    }
}

// The window's root around the shared UI's own root (StatusBarHost), which
// answers the status bar. The home indicator fades while a screen runs full
// screen (the Overlay Studio, the trip's fullscreen map), as Android hides
// its navigation bar there; that answer is a UIKit category property, which
// Kotlin cannot override, so it lives here.
final class FullScreenHost: UIViewController {
    private let inner: UIViewController

    init(_ inner: UIViewController) {
        self.inner = inner
        super.init(nibName: nil, bundle: nil)
    }

    required init?(coder: NSCoder) { fatalError("not from a storyboard") }

    override func viewDidLoad() {
        super.viewDidLoad()
        addChild(inner)
        inner.view.frame = view.bounds
        inner.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(inner.view)
        inner.didMove(toParent: self)
        // Picture-in-picture floats a layer that must sit in the window: under
        // the shared UI, out of sight (PipBridge, IosPip).
        if #available(iOS 15.0, *) { IosPip.shared.bridge = PipBridge(host: view) }
    }

    override var childForStatusBarStyle: UIViewController? { inner }
    override var childForStatusBarHidden: UIViewController? { inner }
    override var prefersHomeIndicatorAutoHidden: Bool { StatusBarHostKt.fullScreenNow() }
    // The screen showing says which way it may turn (StatusBarHost.allowLandscape).
    override var supportedInterfaceOrientations: UIInterfaceOrientationMask {
        StatusBarHostKt.landscapeAllowedNow() ? .allButUpsideDown : .portrait
    }
}
