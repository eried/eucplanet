package com.eried.eucplanet.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.eried.eucplanet.resources.*
import org.jetbrains.compose.resources.StringResource

@Entity(tableName = "alarm_rules")
data class AlarmRule(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String = "",
    val enabled: Boolean = true,
    val sortOrder: Int = 0,

    // Condition
    val metric: String = AlarmMetric.SPEED.name,
    val comparator: String = AlarmComparator.GREATER_EQUAL.name,
    val threshold: Float = 30f,

    // Beep action
    val beepEnabled: Boolean = false,
    val beepFrequency: Int = 1000,   // Hz: 400-3000 (the pitch AT the threshold)
    val beepDurationMs: Int = 300,   // per beep
    val beepCount: Int = 1,          // 1=single, 2=double, 3=triple
    /**
     * Pitch modulation FACTOR, stored x100 (100 = 1.0x = unchanged, the default).
     * The pitch ramps toward [beepFrequency] * factor as the value pushes past the
     * threshold. Above 1.0x ramps the pitch up; below 1.0x (down to 0.1x) reduces
     * it. See [com.eried.eucplanet.service.AlarmLogic.modulatedBeepHz].
     */
    val beepModulation: Int = 100,
    /**
     * Silence in ms between repeated beeps AND between the beep and the voice.
     * 0 = back-to-back (lets a Many + cooldown-0 alarm sound near-continuous).
     */
    val beepGapMs: Int = 100,
    /**
     * Attack/release ramp as a percent of the beep duration (0..50). 0 = crisp
     * (short click-guard only), 50 = a pure raised-cosine swell with no flat top.
     * Higher = smoother "up and down"; with gap 0 the swells butt together into a
     * continuous undulating tone. See [com.eried.eucplanet.service.TonePlayer].
     */
    val beepTransitionPct: Int = 12,
    /**
     * Oscillator shape: 0=Sine (pure, default), 1=Triangle, 2=Square, 3=Saw,
     * 4=FM (metallic). Drives the timbre before [beepEffect] is applied. See
     * [com.eried.eucplanet.service.TonePlayer].
     */
    val beepWaveform: Int = 0,
    /**
     * Post effect on the tone: 0=None, 1=Drive (waveshaper grit), 2=Sweep
     * (resonant low-pass whose cutoff tracks the pitch), 3=Crush (bitcrush
     * lo-fi). Applied on top of [beepWaveform].
     */
    val beepEffect: Int = 0,
    /**
     * Base beep loudness as a percent of the phone's system media volume (the
     * hard ceiling). 100 = as loud as the app plays it today; lower = quieter.
     */
    val beepVolume: Int = 100,
    /**
     * Volume modulation FACTOR, stored x100 (100 = 1.0x = constant, the default).
     * The volume ramps toward [beepVolume] * factor as the value pushes past the
     * threshold. Above 1.0x ramps it louder (capped at 100); below 1.0x reduces it.
     */
    val beepVolumeModulation: Int = 100,
    /** Legacy (unused since modulation became a base*factor multiplier). */
    val beepModulationReachPct: Int = 50,
    /** Legacy (unused since modulation became a base*factor multiplier). */
    val beepVolumeReachPct: Int = 50,

    // Voice action
    val voiceEnabled: Boolean = false,
    val voiceText: String = "Warning! {metric} at {value}",

    // Vibrate action
    val vibrateEnabled: Boolean = false,
    val vibrateDurationMs: Int = 500,
    /**
     * Where the buzz fires when [vibrateEnabled] is true: "PHONE", "WATCH",
     * or "BOTH". Defaults to BOTH so a rider gets the haptic on whichever
     * device they're paying attention to, if no watch is paired, the WATCH
     * branch in [com.eried.eucplanet.wear.WatchVibrator] silently no-ops.
     * The storage key stays "BOTH" for backup/sync compatibility even though
     * the UI label is "All".
     */
    val vibrateTarget: String = "BOTH",

    // Timing
    val cooldownSeconds: Int = 5,
    /**
     * "Many" (true, the default) re-alerts every [cooldownSeconds] for as long
     * as the value stays past the threshold; "Once" (false) alerts a single
     * time per crossing. Default is Many so a sustained danger (held overspeed,
     * high PWM) keeps reminding the rider rather than beeping once and going
     * quiet. Only affects newly created rules; existing rules keep their saved
     * value. See [com.eried.eucplanet.service.AlarmLogic.shouldFire].
     */
    val repeatWhileActive: Boolean = true,

    /**
     * Predictive lead time in milliseconds. 0 (default) = fire the instant the
     * threshold is crossed, exactly as before. When > 0, the engine also fires
     * early if the recent trend projects the value across the threshold within
     * this window (e.g. 1000 = "warn me ~1 s before PWM is about to hit 95%").
     * Only triggers while moving toward the threshold; a flat or retreating
     * value never fires predictively. See [com.eried.eucplanet.service.AlarmEngine].
     */
    val leadTimeMs: Int = 0,

    // Wheel binding
    /**
     * When set, the rule fires ONLY while this wheel (its BLE address, or a
     * virtual wheel's pseudo-address) is the connected one. Null keeps the
     * classic behaviour: the rule applies to whatever wheel is connected.
     * Stamped from the live connection when the rider enables "Only this
     * wheel" in the editor's Advanced section.
     */
    val wheelAddress: String? = null,
    /**
     * Display name of the bound wheel, captured at bind time so the rule row
     * can say which wheel it belongs to even while that wheel is away.
     */
    val wheelName: String? = null
)

/** The family a metric is filed under: its own name unless it shares one. */
val AlarmMetric.groupKey: String get() = groupOf ?: name

enum class AlarmMetric(
    val labelRes: StringResource,
    val unit: String,
    /** Name spoken by voice alarms, defaults to the on-screen label. */
    val voiceLabelRes: StringResource = labelRes,
    /**
     * The natural direction to watch this metric in. Applied as the condition
     * when the rider first picks the metric in the editor, so a low-battery
     * alarm is born as "< " and an overspeed alarm as ">=", instead of every
     * metric defaulting to ">=". The rider can still flip it.
     *  - >= (too high): speed, PWM, temperature, current, approach speed
     *  - <  (too low / too close): battery, voltage, car distance
     */
    val defaultComparator: AlarmComparator = AlarmComparator.GREATER_EQUAL,
    /**
     * Name in the LIST of choices, where there is room to spell it out.
     *
     * [labelRes] is what the field shows once the metric is chosen and has to
     * fit; this is what the rider reads while deciding. Most metrics want the
     * same string for both, which is the default.
     */
    val longLabelRes: StringResource = labelRes,
    /**
     * Which family this metric is filed under in the rule list.
     *
     * Its own name for almost everything. Two metrics that measure the same
     * quantity a different way share one, so a rider sees one heading with
     * both rules under it rather than two headings saying nearly the same
     * word.
     */
    val groupOf: String? = null,
) {
    SPEED(Res.string.alarm_metric_speed, "km/h"),
    BATTERY(Res.string.alarm_metric_battery, "%", defaultComparator = AlarmComparator.LESS_THAN),
    /**
     * Battery percent with the load taken out of it.
     *
     * Watched from below, like BATTERY, and the reason to prefer it: on an
     * 84 V pack the raw percentage dives under acceleration and recovers on
     * the overrun, so a rule on the raw value either cries wolf on every hill
     * or is set so low it fires too late to matter. The envelope only moves
     * when the charge moved, so the threshold means what the rider thinks it
     * means.
     *
     * Shown as "Battery (est)" rather than "Battery envelope": two words did
     * not fit the metric field and wrapped onto a second line, and "envelope"
     * is the name of the technique rather than of the thing a rider wants.
     * What they want is the battery, estimated properly.
     */
    BATTERY_ENVELOPE(
        Res.string.alarm_metric_battery_envelope,
        "%",
        // Spoken as "battery". The reading IS the battery; the envelope is
        // only how it was measured, and a rider does not want the word
        // estimate read at them every time it fires.
        voiceLabelRes = Res.string.alarm_metric_battery,
        defaultComparator = AlarmComparator.LESS_THAN,
        longLabelRes = Res.string.alarm_metric_battery_envelope_long,
        groupOf = "BATTERY",
    ),
    TEMPERATURE(Res.string.alarm_metric_temperature, "°C"),
    PWM(Res.string.alarm_metric_pwm, "%", Res.string.alarm_metric_pwm_voice),
    VOLTAGE(Res.string.alarm_metric_voltage, "V", defaultComparator = AlarmComparator.LESS_THAN),
    CURRENT(Res.string.alarm_metric_current, "A"),
    TORQUE(Res.string.alarm_metric_torque, "Nm"),
    PHASE_CURRENT(Res.string.alarm_metric_phase_current, "A", Res.string.alarm_metric_phase_current_voice),
    /**
     * The three temperature sensors on their own, where [TEMPERATURE] is only
     * the hottest of them. A rider who wants "tell me when the BATTERY is
     * warm" could not say it: the pack could sit at 50 while the controller
     * ran hotter and swallowed the alarm.
     */
    MOTOR_TEMP(Res.string.alarm_metric_motor_temp, "\u00b0C"),
    CONTROLLER_TEMP(Res.string.alarm_metric_controller_temp, "\u00b0C"),
    BATTERY_TEMP(Res.string.alarm_metric_battery_temp, "\u00b0C"),
    /**
     * Total and lateral acceleration. Worth an alarm for the rider who wants
     * to know they are cornering harder than they meant to, and as a crude
     * impact signal.
     */
    G_FORCE(Res.string.alarm_metric_g_force, "g"),
    LATERAL_G(Res.string.alarm_metric_lateral_g, "g"),
    /**
     * BLE link strength, in dBm and therefore negative: -50 is a good link,
     * -95 is one about to drop. Watched from below so the rule reads the way
     * the numbers do.
     */
    BT_RSSI(Res.string.alarm_metric_bt_rssi, "dBm", defaultComparator = AlarmComparator.LESS_THAN),
    /**
     * TPMS tire pressure, held in kPa like [WheelData.tirePressureKpa] and
     * shown in the rider's psi or bar. Watched from below: a tyre losing air
     * is the thing worth being told about, and it is the failure a rider
     * cannot feel until it is already bad.
     */
    TIRE_PRESSURE(
        Res.string.alarm_metric_tire_pressure,
        "kPa",
        defaultComparator = AlarmComparator.LESS_THAN,
    ),
    /**
     * Battery percent of the valve cap speaking for the tyre. Watched from
     * below, like the GPS box's. Skipped while no cap says (a wheel's own
     * relayed sensor never does).
     */
    TPMS_BATTERY(
        Res.string.alarm_metric_tpms_battery_short, "%",
        Res.string.alarm_metric_tpms_battery,
        defaultComparator = AlarmComparator.LESS_THAN,
    ),
    /** Energy spent this ride, for a rider who plans by Wh rather than percent. */
    WH_CONSUMED(Res.string.alarm_metric_wh_consumed, "Wh"),
    /**
     * Consumption over the rolling window. Watched high: it climbing is the
     * early warning that the way home will not go as far as the way out.
     */
    WH_PER_KM(Res.string.alarm_metric_wh_per_km, "Wh/km"),
    /** Range left at the current rate. Watched low, like battery. */
    RANGE_ESTIMATE(
        Res.string.alarm_metric_range,
        "km",
        defaultComparator = AlarmComparator.LESS_THAN,
    ),

    /**
     * Speed from the phone's own GPS in km/h. Evaluated off the phone location
     * stream via [com.eried.eucplanet.service.AlarmEngine.evaluateGpsSpeed], so
     * it works with no wheel connected. Only checked on a fresh location fix.
     */
    GPS_SPEED(Res.string.alarm_metric_gps_speed, "km/h"),

    /**
     * Altitude above sea level in metres, off the same phone fix as
     * [GPS_SPEED]. Watched upwards by default: the rider climbing past a
     * height is the alarm worth having, and a low-altitude one is rarely
     * meaningful when sea level is the floor.
     */
    GPS_ALTITUDE(Res.string.alarm_metric_gps_altitude, "m"),

    /**
     * Speed from the paired external GPS box (RaceBox / Dragy) in km/h.
     * Evaluated off [com.eried.eucplanet.data.repository.ExternalGpsRepository]
     * via [com.eried.eucplanet.service.AlarmEngine.evaluateExternalGps]. Short
     * label for the narrow selector; full name spoken by voice.
     */
    EXTERNAL_GPS_SPEED(
        Res.string.alarm_metric_external_gps_speed_short, "km/h",
        Res.string.alarm_metric_external_gps_speed
    ),

    /**
     * Battery percent of the paired external GPS box (RaceBox / Dragy). Pair
     * with LESS_THAN: "warn when the GPS box drops below 15%". Evaluated off
     * [com.eried.eucplanet.data.repository.ExternalGpsRepository] via
     * [com.eried.eucplanet.service.AlarmEngine.evaluateExternalGps], not the
     * wheel loop, so it fires even with no wheel connected. Short label for
     * the narrow selector; full name spoken by voice.
     */
    EXTERNAL_GPS_BATTERY(
        Res.string.alarm_metric_external_gps_battery_short, "%",
        Res.string.alarm_metric_external_gps_battery,
        defaultComparator = AlarmComparator.LESS_THAN
    ),

    /**
     * Distance in metres to the closest tracked vehicle from the rear-view
     * radar. Pair with the LESS_THAN comparator: "trigger when the closest
     * car is closer than 40 m". Only fires when at least one threat is
     * present in the latest frame, an empty frame is treated as "no value"
     * rather than "0 metres" so a clear lane doesn't keep tripping the rule.
     */
    RADAR_DISTANCE(Res.string.alarm_metric_radar_distance, "m", defaultComparator = AlarmComparator.LESS_THAN),

    /**
     * Approach speed in km/h of the fastest closing vehicle. Pair with
     * GREATER_EQUAL: "trigger when a car is closing at 60 km/h or more".
     */
    RADAR_APPROACH_SPEED(Res.string.alarm_metric_radar_approach, "km/h")
}

enum class AlarmComparator(val labelRes: StringResource, val symbol: String) {
    GREATER_EQUAL(Res.string.alarm_cmp_ge, "≥"),
    LESS_THAN(Res.string.alarm_cmp_lt, "<");

    companion object {
        // Map legacy stored strings to the reduced set; safe fallback to GREATER_EQUAL.
        fun parse(raw: String?): AlarmComparator = when (raw) {
            "GREATER_EQUAL", "GREATER_THAN" -> GREATER_EQUAL
            "LESS_THAN", "LESS_EQUAL" -> LESS_THAN
            else -> GREATER_EQUAL
        }
    }
}
