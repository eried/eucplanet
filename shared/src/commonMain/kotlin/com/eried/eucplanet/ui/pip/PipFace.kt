package com.eried.eucplanet.ui.pip

import androidx.compose.runtime.Composable
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.util.Units

/**
 * What the picture-in-picture window shows. Two faces, picked by the rider
 * (Settings, pipMode): four large readings, or the gauge beside their own
 * dashboard metrics. Android draws it in its PIP window (MainActivity); the
 * iPhone draws it offscreen into the frames of its PiP video (IosPip).
 */
@Composable
fun PipFace(settings: AppSettings, data: WheelData, connected: Boolean) {
    val sUnit = Units.effectiveSpeedUnit(settings)
    val dUnit = Units.effectiveDistanceUnit(settings)
    if (settings.pipMode == "SIMPLE") {
        PipSimple(
            data = data,
            connected = connected,
            speedUnit = sUnit,
            distanceUnit = dUnit,
        )
    } else {
        PipDashboard(
            data = data,
            connected = connected,
            metricOrder = settings.dashboardMetricOrder,
            // Same rounding the dashboard uses for its dial: next 10 above
            // the tiltback, never below 30, so the needle sits where the
            // rider is used to seeing it.
            maxSpeed = Units.speed(
                (((settings.tiltbackSpeedKmh / 10f).toInt() + 1) * 10f).coerceAtLeast(30f),
                sUnit,
            ),
            speedUnit = sUnit,
            distanceUnit = dUnit,
            tempUnit = Units.effectiveTempUnit(settings),
        )
    }
}
