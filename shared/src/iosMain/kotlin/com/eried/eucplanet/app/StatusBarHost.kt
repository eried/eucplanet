package com.eried.eucplanet.app

import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UIStatusBarStyle
import platform.UIKit.UIStatusBarStyleDarkContent
import platform.UIKit.UIStatusBarStyleLightContent
import platform.UIKit.UIViewAutoresizingFlexibleHeight
import platform.UIKit.UIViewAutoresizingFlexibleWidth
import platform.UIKit.UIViewController
import platform.UIKit.UIEvent
import platform.UIKit.UIEventSubtype
import platform.UIKit.UIEventSubtypeMotionShake
import platform.UIKit.addChildViewController
import platform.UIKit.didMoveToParentViewController
import platform.UIKit.setNeedsUpdateOfHomeIndicatorAutoHidden
import platform.UIKit.UIInterfaceOrientationMaskPortrait
import platform.UIKit.UIWindowSceneGeometryPreferencesIOS
import platform.UIKit.setNeedsUpdateOfSupportedInterfaceOrientations

/**
 * The window's root: holds the Compose controller and answers the status bar
 * style, so the clock and battery read dark on a light theme and light on a
 * dark one, whatever the iPhone's own appearance is.
 */
@OptIn(ExperimentalForeignApi::class)
internal class StatusBarHost : UIViewController(nibName = null, bundle = null) {
    /** The controller shown full size inside; set before the window shows it. */
    lateinit var child: UIViewController

    /** Light text, for a dark theme. The app starts dark, as its launch screen. */
    var lightContent: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            setNeedsStatusBarAppearanceUpdate()
        }

    /**
     * Full screen: no status bar and the home indicator fades, while the
     * Overlay Studio or the trip's fullscreen map shows, as Android hides
     * both system bars there.
     */
    var hidden: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            setNeedsStatusBarAppearanceUpdate()
            // The home indicator is answered by the Swift root around this one
            // (SceneDelegate.swift FullScreenHost): the call is a UIKit category
            // method, which Kotlin can call but not override.
            parentViewController?.setNeedsUpdateOfHomeIndicatorAutoHidden()
        }

    /**
     * Whether the screen showing may turn to landscape, from the rider's
     * rotate settings for it (MainViewController), as Android's
     * requestedOrientation. Off turns a landscape phone back to portrait.
     */
    var allowLandscape: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            // Answered by the Swift root (SceneDelegate.swift FullScreenHost),
            // as the home indicator: a category property Kotlin cannot override.
            parentViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
            if (!value) {
                view.window?.windowScene?.requestGeometryUpdateWithPreferences(
                    UIWindowSceneGeometryPreferencesIOS(UIInterfaceOrientationMaskPortrait),
                    errorHandler = null,
                )
            }
        }

    /** A shake, while Service mode is on: opens the debug overlay, as volume-up does on Android. */
    var onShake: () -> Unit = {}

    // First responder, so the shake reaches this controller.
    override fun canBecomeFirstResponder(): Boolean = true

    override fun viewDidAppear(animated: Boolean) {
        super.viewDidAppear(animated)
        becomeFirstResponder()
    }

    // A text field takes first responder and leaves none when it lets go, so
    // shakes stopped arriving after any typing: take it back when the keyboard
    // goes and when the app comes forward. Held so the observers live with the host.
    private val responderObservers = listOf(
        platform.UIKit.UIKeyboardDidHideNotification,
        platform.UIKit.UIApplicationDidBecomeActiveNotification,
    ).map { name ->
        platform.Foundation.NSNotificationCenter.defaultCenter.addObserverForName(
            name, null, platform.Foundation.NSOperationQueue.mainQueue,
        ) { _ -> if (isViewLoaded() && view.window != null) becomeFirstResponder() }
    }

    override fun motionEnded(motion: UIEventSubtype, withEvent: UIEvent?) {
        if (motion == UIEventSubtypeMotionShake && com.eried.eucplanet.diagnostics.DiagnosticsLogger.enabled.value) onShake()
        else super.motionEnded(motion, withEvent)
    }

    override fun viewDidLoad() {
        super.viewDidLoad()
        StatusBarHosts.current = this
        addChildViewController(child)
        child.view.setFrame(view.bounds)
        child.view.autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
        view.addSubview(child.view)
        child.didMoveToParentViewController(this)
    }

    override fun preferredStatusBarStyle(): UIStatusBarStyle =
        if (lightContent) UIStatusBarStyleLightContent else UIStatusBarStyleDarkContent

    override fun prefersStatusBarHidden(): Boolean = hidden
}

/** Whether the screen showing may turn to landscape; SceneDelegate.swift answers iOS by it. */
fun landscapeAllowedNow(): Boolean = StatusBarHosts.current?.allowLandscape == true

/** Whether a screen runs full screen now; SceneDelegate.swift fades the home indicator by it. */
fun fullScreenNow(): Boolean = StatusBarHosts.current?.hidden == true

/** The window's root once it shows, for screens that change the status bar. */
internal object StatusBarHosts {
    var current: StatusBarHost? = null
}
