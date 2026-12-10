package com.eried.eucplanet.watch

import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.NavState
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.model.arrowAngleDeg
import com.eried.eucplanet.util.Units

/**
 * What the phone tells a watch app, the same on both phones: Android sends
 * it over the Wearable Data Layer to the Wear OS app, the iPhone over
 * WatchConnectivity to the Apple Watch app. The keys are the Wear OS app's
 * own (wear/.../bridge/WatchProtocol.kt WatchKeys), short because the
 * snapshot goes out several times a second; WatchWireTest keeps them equal.
 */
object WatchWire {
    const val CONNECTED = "c"
    const val SPEED = "s"
    const val BATTERY = "b"
    const val PHONE_BATT = "b2"
    const val VOLTAGE = "v"
    const val CURRENT = "i"
    const val PWM = "p"
    const val TEMP = "t"
    const val TRIP_KM = "tr"
    const val TORQUE = "tq"
    const val LIGHT_ON = "l"
    const val MAX_SPEED = "ms"
    const val WHEEL_NAME = "n"
    const val HAS_HORN = "ch"
    const val HAS_LIGHT = "cl"
    const val IMPERIAL = "im"
    const val UNIT_SPEED = "us"
    const val UNIT_DISTANCE = "ud"
    const val UNIT_TEMP = "ut"
    const val ACCENT = "ac"
    const val THEME = "thm"
    const val TIMESTAMP = "ts"
    const val GPS_SPEED = "gs"
    const val GPS_SOURCE = "gsr"
    const val OPT_KEEP_ON = "wko"
    const val OPT_KEEP_ON_NAV = "wkn"
    const val MAP_ENABLED = "wme"
    const val MAP_SHOW_TELEMETRY = "wmt"
    const val OPT_SHOW_WHEEL_BATT = "wsb"
    const val OPT_SHOW_PHONE_BATT = "wpb"
    const val OPT_SHOW_WATCH_BATT = "wwb"
    const val OPT_PWM_DISPLAY = "wpd"
    const val OPT_SHOW_SPEED_UNIT = "wsu"
    const val OPT_SHOW_CLOCK = "wclk"
    const val OPT_PRIORITIZE_PWM = "wpp"
    const val OPT_DIAL_ROTATION = "wrot"
    const val OPT_GAUGE_BAND = "wgb"
    const val OPT_GAUGE_ORANGE = "wgo"
    const val OPT_GAUGE_RED = "wgr"
    const val STEM1_CLICK = "s1c"
    const val STEM1_HOLD = "s1h"
    const val STEM2_CLICK = "s2c"
    const val STEM2_HOLD = "s2h"
    const val SCREEN1_CLICK = "b1c"
    const val SCREEN1_HOLD = "b1h"
    const val SCREEN2_CLICK = "b2c"
    const val SCREEN2_HOLD = "b2h"
    const val HAPTIC_ON_ACTION = "hap"
    const val DIAG = "dg"
    const val NAV_ACTIVE = "na"
    const val NAV_ANGLE = "ng"
    const val NAV_PRIMARY = "np"
    const val NAV_DISTANCE = "nd"
    const val NAV_ARRIVED = "nar"

    /** How often the state goes out, by the rider's watch update rate. */
    fun publishIntervalMsFor(rate: String): Long = when (rate) {
        "CONSERVATIVE" -> 750L
        "FAST" -> 150L
        else -> 250L
    }

    /** With no wheel and no route the state barely changes: this often, inside the watch's 3 s "phone still here" window. */
    const val IDLE_PUBLISH_INTERVAL_MS = 2_000L

    /**
     * The watch dial's top, the phone dashboard's: one step of ten above the
     * tiltback in force (the safety tiltback while Legal mode is on), never
     * under 30 km/h so the dial stays usable when the wheel reports none.
     */
    fun gaugeMaxKmh(settings: AppSettings, safetyActive: Boolean): Float {
        val tilt = if (safetyActive) settings.safetyTiltbackKmh else settings.tiltbackSpeedKmh
        return (((tilt / 10f).toInt() + 1) * 10f).coerceAtLeast(30f)
    }

    /**
     * One state snapshot. Values are Boolean, Int, Long, Float or String,
     * which both transports carry as they are.
     *
     * [speedMultiplier] is the console's display multiplier (1 normally): the
     * watch only shows telemetry, so faking it there records nothing.
     * [accentArgb] and [packedTheme] are ThemeAccent.primaryArgb and
     * ThemeAccent.packForWatch of the active theme. [gps] is the dashboard's
     * GPS extra speed (km/h and "EXTERNAL" or "PHONE"), or null for none.
     */
    fun statePayload(
        data: WheelData,
        connected: Boolean,
        wheelName: String?,
        maxSpeedKmh: Float,
        settings: AppSettings,
        phoneBatteryPct: Int,
        accentArgb: String,
        packedTheme: String,
        nav: NavState,
        gps: Pair<Float, String>?,
        diagnostics: Boolean,
        nowMs: Long,
        speedMultiplier: Float = 1f,
    ): Map<String, Any> {
        // The nav popup mirror: off when the rider did not opt in, or the
        // phone popup is minimized or timed out. The content fields are not
        // cleared with it: the watch re-reads them while its overlay fades.
        val navShow = nav.active && !nav.minimized && nav.cueVisible && settings.watchShowNavigation
        val speedUnit = Units.effectiveSpeedUnit(settings)
        return mapOf(
            CONNECTED to connected,
            WHEEL_NAME to (wheelName ?: ""),
            SPEED to data.speed * speedMultiplier,
            BATTERY to data.batteryPercent,
            PHONE_BATT to phoneBatteryPct,
            VOLTAGE to data.voltage,
            CURRENT to data.current,
            PWM to data.pwm,
            TEMP to data.maxTemperature,
            TRIP_KM to data.tripDistance,
            TORQUE to data.torque,
            LIGHT_ON to data.lightOn,
            MAX_SPEED to maxSpeedKmh,
            // Every wheel the app reads has a horn and a light today.
            HAS_HORN to true,
            HAS_LIGHT to true,
            UNIT_SPEED to speedUnit,
            UNIT_DISTANCE to Units.effectiveDistanceUnit(settings),
            UNIT_TEMP to Units.effectiveTempUnit(settings),
            // A coarse fallback for a watch app older than the unit codes.
            IMPERIAL to (speedUnit == "mph"),
            ACCENT to accentArgb,
            THEME to packedTheme,
            OPT_KEEP_ON to settings.watchKeepScreenOn,
            OPT_KEEP_ON_NAV to (settings.watchMap.keepScreenOnDuringNavigation && nav.active),
            MAP_ENABLED to settings.watchMap.enabled,
            MAP_SHOW_TELEMETRY to settings.watchMap.showTelemetry,
            OPT_SHOW_WHEEL_BATT to settings.watchShowWheelBattery,
            OPT_SHOW_PHONE_BATT to settings.watchShowPhoneBattery,
            OPT_SHOW_WATCH_BATT to settings.watchShowWatchBattery,
            OPT_PWM_DISPLAY to settings.watchPwmDisplay,
            OPT_SHOW_SPEED_UNIT to settings.watchShowSpeedUnit,
            OPT_SHOW_CLOCK to settings.watchShowClock,
            OPT_PRIORITIZE_PWM to settings.watchPrioritizePwm,
            OPT_DIAL_ROTATION to settings.watchDialRotationDeg,
            OPT_GAUGE_BAND to settings.showGaugeColorBand,
            OPT_GAUGE_ORANGE to settings.gaugeOrangeThresholdPct,
            OPT_GAUGE_RED to settings.gaugeRedThresholdPct,
            STEM1_CLICK to settings.watchStem1Click,
            STEM1_HOLD to settings.watchStem1Hold,
            STEM2_CLICK to settings.watchStem2Click,
            STEM2_HOLD to settings.watchStem2Hold,
            SCREEN1_CLICK to settings.watchScreen1Click,
            SCREEN1_HOLD to settings.watchScreen1Hold,
            SCREEN2_CLICK to settings.watchScreen2Click,
            SCREEN2_HOLD to settings.watchScreen2Hold,
            HAPTIC_ON_ACTION to settings.watchHapticOnAction,
            DIAG to diagnostics,
            GPS_SPEED to (gps?.first ?: Float.NaN),
            GPS_SOURCE to (gps?.second ?: ""),
            NAV_ACTIVE to navShow,
            NAV_ANGLE to nav.arrowAngleDeg(),
            NAV_PRIMARY to nav.primaryText,
            NAV_DISTANCE to nav.distanceText,
            NAV_ARRIVED to nav.arrived,
            // A fresh value every time, so an unchanged snapshot still arrives as the heartbeat.
            TIMESTAMP to nowMs,
        )
    }
}

/** What a watch sends back: its buttons, the same strings on both watches (WatchControl on Wear OS). */
object WatchCommands {
    /** The Apple Watch link's message keys: a command, and the alarm buzz's length in ms. */
    const val KEY = "cmd"
    const val VIBRATE_KEY = "vib"

    const val HORN = "horn"
    const val LIGHT_ON = "light_on"
    const val LIGHT_OFF = "light_off"
    /** An ActionCatalog key the phone runs (a stem button's binding). */
    const val ACTION_PREFIX = "action:"
    /** An input event for Service mode's log, sent only while it records. */
    const val DEBUG_PREFIX = "debug:"

    /** Runs one [command] from a watch. False when it was not understood. */
    fun handle(
        command: String,
        horn: () -> Unit,
        toggleLight: () -> Unit,
        runAction: (String) -> Unit,
        note: (String) -> Unit,
    ): Boolean {
        when {
            command == HORN -> horn()
            command == LIGHT_ON || command == LIGHT_OFF -> toggleLight()
            command.startsWith(ACTION_PREFIX) -> runAction(command.removePrefix(ACTION_PREFIX))
            command.startsWith(DEBUG_PREFIX) -> note(command.removePrefix(DEBUG_PREFIX))
            else -> return false
        }
        return true
    }
}
