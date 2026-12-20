package com.eried.eucplanet.app

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.ble.IosWheelLink
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.resources.*
import com.eried.eucplanet.data.model.NotificationActionType
import com.eried.eucplanet.data.model.WidgetActionType
import com.eried.eucplanet.service.RideNotificationText
import com.eried.eucplanet.service.RideQuickActions
import com.eried.eucplanet.util.Units
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The lock-screen Live Activity, written in Swift (iosApp/RideLiveActivity.swift,
 * ActivityKit) and registered here at launch. Kotlin decides what it says.
 */
interface RideActivityBridge {
    /** [actionKeys] are NotificationActionType keys, [actionLabels] their labels, in slot order. */
    /** False when iOS refused it (it starts them only with the app in front). */
    fun start(title: String, text: String, actionKeys: List<String>, actionLabels: List<String>): Boolean
    fun update(title: String, text: String, actionKeys: List<String>, actionLabels: List<String>)
    fun end()
    /** Ends any left from an earlier run (a force quit or a crash mid ride). */
    fun endLeftovers()
}

/**
 * The iOS counterpart of Android's ongoing ride notification: up while a
 * wheel is connected or guidance runs, with the wheel's name over the same
 * line Android shows ([RideNotificationText], or the next move while
 * navigating), refreshed at most once a second and only when the text
 * changes, as the notification is. Its buttons are the rider's quick
 * actions ([RideQuickActions], as WheelService's), pressed through
 * RideActionIntent (iOS 17) into [press].
 */
object RideActivity {
    var bridge: RideActivityBridge? = null
        set(value) {
            field = value
            // Opened by the rider with nothing shown yet: one still on the lock
            // screen is from a run that ended without taking it down (a force
            // quit), and is stale. A background relaunch keeps it to carry on.
            if (!shown && platform.UIKit.UIApplication.sharedApplication.applicationState !=
                platform.UIKit.UIApplicationState.UIApplicationStateBackground
            ) value?.endLeftovers()
        }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var shown = false
    private var lastText: String? = null
    private var lastAt = 0L
    private var lastStartTry = 0L

    /** What the buttons read besides the telemetry. */
    private data class ButtonState(
        val locked: Boolean,
        val recording: Boolean,
        val lockedDown: Boolean,
        val enabled: Boolean,
        val csv: String,
    )

    fun follow(link: IosWheelLink, data: StateFlow<WheelData>) {
        scope.launch {
            val buttons = combine(
                IosAppGraph.wheel.locked, IosTrips.recording, IosLockdown.controller.engaged,
                // Re-read when the rider changes the picks, not on every settings write.
                IosAppGraph.settings.settings.map { it.notificationActionsEnabled to it.notificationActions }
                    .distinctUntilChanged(),
            ) { locked, recording, lockedDown, picks ->
                ButtonState(locked, recording, lockedDown, picks.first, picks.second)
            }
            // The next move takes over the text while guiding, as on Android.
            val nav = IosAppGraph.navigation.navState
                .map { if (it.active) NavLine(it.primaryText, it.distanceText) else null }
                .distinctUntilChanged()
            combine(link.connectionState, link.connectedDeviceName, data, buttons, nav) { s, n, d, b, g ->
                Ride(s, n, d, b, g)
            }.collect { r -> show(r.state, r.name, r.data, r.buttons, r.nav) }
        }
    }

    /** The guidance line: the next move and how far it is. */
    private data class NavLine(val primary: String, val distance: String)

    private data class Ride(
        val state: ConnectionState,
        val name: String?,
        val data: WheelData,
        val buttons: ButtonState,
        val nav: NavLine?,
    )

    /**
     * A button pressed on the Live Activity or a home screen widget. Lock,
     * light, horn and record run through the shared ActionExecutor, as every
     * other surface's press does; Disconnect and Stop all act on the app, as
     * WheelService's intents do. A stale button pressed after lockdown
     * engaged does nothing.
     */
    fun press(key: String) {
        // The home screen widgets press through here too; their voice button
        // is the one key the Live Activity does not have.
        if (key == WidgetActionType.VOICE.key) return IosWidgets.pressVoice()
        // The weather widgets' refresh button is no quick action either.
        if (key == IosWeatherWidgets.REFRESH_KEY) return IosWeatherWidgets.pressRefresh()
        val type = NotificationActionType.byKey(key) ?: return
        if (IosLockdown.controller.isEngaged()) return
        scope.launch {
            when (type) {
                NotificationActionType.DISCONNECT -> IosAppGraph.wheel.disconnect()
                // The dashboard's Stop all on the iPhone: the trip meter cleared
                // and the wheel let go (an iOS app does not end itself).
                NotificationActionType.STOP_ALL ->
                    IosDashboardPlatform(IosAppGraph.wheel, IosTripMeter.meter).stopAllAndExit()
                NotificationActionType.STOP_NAV -> IosAppGraph.navigation.stop()
                else -> RideQuickActions.executorKey(type, IosTrips.recording.value)?.let { k ->
                    IosAppGraph.actions.executeAction(k, IosAppGraph.settings.currentOrLoad())
                }
            }
        }
    }

    private suspend fun show(state: ConnectionState, name: String?, data: WheelData, buttons: ButtonState, nav: NavLine?) {
        val b = bridge ?: return
        if (state == ConnectionState.DISCONNECTED && nav == null) {
            if (shown) b.end()
            shown = false
            lastText = null
            return
        }
        val settings = IosAppGraph.settings.current.value
        val title = RideNotificationText.title(name, settings.lastDeviceName, getString(Res.string.app_name))
        val unit = Units.effectiveSpeedUnit(settings)
        val unitLabel = getString(Units.speedUnitRes(unit))
        val text = RideNotificationText.text(
            navigating = nav != null,
            navPrimary = nav?.primary.orEmpty(),
            navDistance = nav?.distance.orEmpty(),
            navTitle = getString(Res.string.nav_title),
            moving = data.speed > 0,
            telemetry = {
                RideNotificationText.telemetry(Units.speed(data.speed, unit), unitLabel, data.batteryPercent, data.voltage)
            },
            state = state,
        )
        val quick = RideQuickActions.resolve(
            enabled = buttons.enabled,
            csv = buttons.csv,
            lockedDown = buttons.lockedDown,
            navActive = nav != null,
            locked = buttons.locked,
            lightOn = data.lightOn,
            recording = buttons.recording,
        )
        val keys = quick.map { it.type.key }
        val labels = quick.map { getString(it.label) }
        val line = "$title\n$text\n${labels.joinToString("|")}"
        val now = System.currentTimeMillis()
        if (!shown) {
            // Refused in the background: try again now and then, so it comes up
            // once the rider opens the app instead of never this ride.
            if (now - lastStartTry < START_RETRY_MS) return
            lastStartTry = now
            if (!b.start(title, text, keys, labels)) return
            shown = true
        } else if (line != lastText && now - lastAt >= 1000) {
            b.update(title, text, keys, labels)
        } else return
        lastText = line
        lastAt = now
    }

    private const val START_RETRY_MS = 5_000L
}
