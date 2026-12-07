package com.eried.eucplanet.wear.ui.utils

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** How the speed row fits inside the dial: numeral size factor and leftward shift. */
data class SpeedUnitFit(val scale: Float, val shiftPx: Float)

/**
 * The unit sits right of the numeral ("28 km/h") with an invisible copy on the
 * left so the numeral stays centred. With three digits, a small watch or a long
 * unit ("км/год", "กม./ชม.") it ran into the arc. This keeps the unit inside the
 * arc's inner edge at its own height: first it slides the pair left (at most
 * until the visible pair is centred), then it shrinks the numeral.
 *
 * All values are pixels. [rowCenterDy] is the speed row's centre minus the dial
 * centre (negative above it). [measure] gives the numeral's width and line
 * height at a size factor. The unit is bottom-aligned in the row, lifted by
 * [unitBottomPad].
 */
fun fitSpeedAndUnit(
    innerRadius: Float,
    rowCenterDy: Float,
    measure: (scale: Float) -> Pair<Float, Float>,
    unitW: Float,
    unitH: Float,
    unitBottomPad: Float,
    gap: Float,
    minScale: Float = 0.6f,
): SpeedUnitFit {
    fun reach(top: Float, bottom: Float): Float {
        val d = max(abs(top), abs(bottom))
        return if (d >= innerRadius) 0f else sqrt(innerRadius * innerRadius - d * d)
    }
    var scale = 1f
    while (true) {
        val (speedW, speedH) = measure(scale)
        val unitBottom = rowCenterDy + speedH / 2f - unitBottomPad
        val unitReach = reach(unitBottom - unitH, unitBottom)
        // Digits fill roughly the middle 64% of the line height.
        val numReach = reach(rowCenterDy - speedH * 0.32f, rowCenterDy + speedH * 0.32f)
        val over = speedW / 2f + gap + unitW - unitReach
        val maxShift = (gap + unitW) / 2f
        if (over <= 0f) return SpeedUnitFit(scale, 0f)
        if (over <= maxShift && speedW / 2f + over <= numReach) return SpeedUnitFit(scale, over)
        if (scale <= minScale) return SpeedUnitFit(scale, maxShift)
        scale = max(minScale, scale * 0.9f)
    }
}
