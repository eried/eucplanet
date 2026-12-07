package com.eried.eucplanet.wear.ui.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class SpeedUnitFitTest {

    // A 384 px dial: inner edge at 150 px, speed row 70 px above the centre.
    private val inner = 150f
    private val rowDy = -70f
    private val unitH = 30f
    private val pad = 36f
    private val gap = 6f

    private fun digits(n: Int) = { f: Float -> (n * 60f * f) to (140f * f) }

    private fun unitRight(speedW: Float, unitW: Float, shift: Float) = speedW / 2f + gap + unitW - shift

    private fun reachAt(speedH: Float): Float {
        val bottom = rowDy + speedH / 2f - pad
        val d = maxOf(kotlin.math.abs(bottom - unitH), kotlin.math.abs(bottom))
        return sqrt(inner * inner - d * d)
    }

    @Test
    fun twoDigitsAndShortUnitStayAsTheyAre() {
        val fit = fitSpeedAndUnit(inner, rowDy, digits(2), unitW = 40f, unitH = unitH, unitBottomPad = pad, gap = gap)
        assertEquals(1f, fit.scale)
        assertEquals(0f, fit.shiftPx)
    }

    @Test
    fun aLittleTooWideSlidesLeftWithoutShrinking() {
        val fit = fitSpeedAndUnit(inner, rowDy, digits(2), unitW = 90f, unitH = unitH, unitBottomPad = pad, gap = gap)
        assertEquals(1f, fit.scale)
        assertTrue(fit.shiftPx > 0f)
        assertTrue(fit.shiftPx <= (gap + 90f) / 2f)
        assertTrue(unitRight(120f, 90f, fit.shiftPx) <= reachAt(140f) + 0.01f)
    }

    @Test
    fun threeDigitsAndALongUnitShrinkTheNumeralUntilTheUnitFits() {
        val unitW = 110f
        val fit = fitSpeedAndUnit(inner, rowDy, digits(3), unitW = unitW, unitH = unitH, unitBottomPad = pad, gap = gap)
        assertTrue(fit.scale < 1f)
        val (w, h) = digits(3)(fit.scale)
        assertTrue(unitRight(w, unitW, fit.shiftPx) <= reachAt(h) + 0.01f)
    }

    @Test
    fun neverShrinksBelowTheFloor() {
        val fit = fitSpeedAndUnit(inner, rowDy, digits(9), unitW = 300f, unitH = unitH, unitBottomPad = pad, gap = gap)
        assertEquals(0.6f, fit.scale, 0.0001f)
    }
}
