package com.eried.eucplanet.ui.metrics

import androidx.compose.runtime.Composable
import com.eried.eucplanet.hud.protocol.AltitudeUnit
import com.eried.eucplanet.platform.stringResource
import com.eried.eucplanet.resources.*
import com.eried.eucplanet.util.Units
import kotlin.math.roundToInt

/**
 * A radar target in the rider's units: how far behind it is, in the unit they
 * read heights and other short lengths in (m or ft), and how fast it closes.
 */
object RadarText {
    /** [metres] in [altitudeUnit], which is "m" or "ft" as [AltitudeUnit.resolve] gives it. */
    fun distance(metres: Int, altitudeUnit: String): Int =
        AltitudeUnit.value(metres.toFloat(), altitudeUnit).roundToInt()

    /** The closing speed in [speedUnit], whole units. */
    fun approach(kmh: Int, speedUnit: String): Int =
        Units.speed(kmh.toFloat(), speedUnit).roundToInt()
}

/** The symbol for a short length: "m" in the rider's language, or "ft". */
@Composable
fun shortLengthUnit(altitudeUnit: String): String =
    if (altitudeUnit == AltitudeUnit.FEET) AltitudeUnit.FEET else stringResource(Res.string.unit_m)

/** "30 m", "98 ft". */
@Composable
fun radarDistanceText(metres: Int, altitudeUnit: String): String =
    "${RadarText.distance(metres, altitudeUnit)} ${shortLengthUnit(altitudeUnit)}"

/** "20 km/h", "12 mph". */
@Composable
fun radarApproachText(kmh: Int, speedUnit: String): String =
    "${RadarText.approach(kmh, speedUnit)} ${stringResource(Units.speedUnitRes(speedUnit))}"
