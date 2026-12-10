package com.eried.eucplanet.hud.overlay

/**
 * HUD-side copy of [com.eried.eucplanet.data.model.WheelData]. Kept in
 * the same shape as the phone class so the ported StudioOverlayElements
 * code that takes a WheelData parameter compiles unchanged on the HUD.
 *
 * Populated by adapting [com.eried.eucplanet.hud.protocol.HudState] in
 * [StudioElementData.from] each frame.
 */

data class WheelData(
    val speed: Float = 0f,
    val voltage: Float = 0f,
    val current: Float = 0f,
    val batteryPercent: Int = 0,
    /** Battery percent with the load taken out of it, NaN before the first
     *  half minute of a ride. Fed from HudState.batteryEnvelope. */
    val batteryEnvelope: Float = Float.NaN,
    val battery1Percent: Float = 0f,
    val battery2Percent: Float = 0f,
    val pwm: Float = 0f,
    val torque: Float = 0f,
    /** Motor phase current in A (signed). Derived on the phone (P6 derives it
     *  from torque) and sent over the wire; 0 when the wheel doesn't provide it. */
    val phaseCurrent: Float = 0f,
    val temperatures: List<Float> = emptyList(),
    val maxTemperature: Float = 0f,
    val tripDistance: Float = 0f,        // km
    val totalDistance: Float = 0f,       // km
    val pitchAngle: Float = 0f,
    val rollAngle: Float = 0f,
    /** Rider GPS latitude in degrees. 0 when there is no fix / not recorded. */
    val latitude: Double = 0.0,
    /** Rider GPS longitude in degrees. 0 when there is no fix / not recorded. */
    val longitude: Double = 0.0,
    /** Battery percent of the paired external GPS box, -1 when none / unknown.
     *  Mirrors the phone class; fed from HudState.externalGpsBatteryPercent. */
    val externalGpsBatteryPercent: Int = -1,
    /** Ground speed in km/h from the paired external GPS box, -1 when none. */
    val externalGpsSpeedKmh: Float = -1f,
    /** Ground speed in km/h from the PHONE's fused GPS, -1 when no fix.
     *  Fed from HudState.phoneGpsSpeedKmh, or from HudState.gpsSpeedKmh
     *  when an older phone sends only that and gpsSource == "PHONE". */
    val gpsSpeedKmh: Float = -1f,
    /** GPS altitude in metres, NaN when there is no fix or it carries no
     *  altitude. Fed from HudState.gpsAltitudeM. */
    val gpsAltitudeM: Float = Float.NaN,
    /** Wh drawn from the pack since connect. Fed from HudState.whConsumed. */
    val whConsumed: Float = 0f,
    /** Consumption over the phone's rolling window in Wh per km, NaN until
     *  the phone can say. Fed from HudState.whPerKm. */
    val whPerKmRecent: Float = Float.NaN,
    /** Remaining range in km at that rate, NaN until the phone can say.
     *  Fed from HudState.rangeKm. */
    val rangeKmEstimate: Float = Float.NaN,
    /** Running trip-meter distance in km (connect-scoped car odometer), -1 when
     *  none. Fed from HudState.tripMeterKm. */
    val tripMeterKm: Float = -1f,
    /** Tire pressure in kPa from a bound TPMS sensor (InMotion P6), 0 when none. */
    val tirePressureKpa: Float = 0f,
    /** Battery 0..100 of the tyre cap, -1 when none. Fed from HudState.tpmsBatteryPercent. */
    val tpmsBatteryPercent: Int = -1,
    /** Phone IMU acceleration magnitude in g, 0 for trips recorded before this. */
    val gForce: Float = 0f,
    /** Phone IMU lateral acceleration in g (+right). 0 for trips recorded before this. */
    val accelX: Float = 0f,
    /** Phone IMU forward acceleration in g (+forward). 0 for trips recorded before this. */
    val accelY: Float = 0f,
    val batteryPower: Int = 0,
    val motorPower: Int = 0,
    val dynamicSpeedLimit: Float = 0f,
    val dynamicCurrentLimit: Float = 0f,
    val lightOn: Boolean = false,
    val pcMode: Int = -1,  // 0=lock, 1=drive, 2=shutdown, 3=idle (-1=unknown/no telemetry yet)
    val timestamp: Long = System.currentTimeMillis()
)
