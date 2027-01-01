package com.eried.eucplanet.ui.recording

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * What the trip charts show: [centerMs] is the moment under the fixed centre
 * line, [spanMs] how much ride fits across the chart. Both in elapsed
 * milliseconds from the start of the whole ride, trimmed or not, so a trim
 * never changes which moment is being read.
 */
data class TimelineView(val centerMs: Double, val spanMs: Double) {
    val startMs: Double get() = centerMs - spanMs / 2
    val endMs: Double get() = centerMs + spanMs / 2
}

/**
 * Pure math for the trip charts' shared timeline.
 *
 * The centre line never moves. A drag slides the ride under it and a pinch
 * zooms around it, so the moment being read stays put while zooming. The view
 * may run past either end of the ride: otherwise the first and last moments
 * could never reach the line.
 */
object ChartTimeline {

    /** Closest zoom. Samples land about once a second, so below this there is
     *  nothing more to see. */
    const val MIN_SPAN_MS = 10_000.0

    /** Gridline steps that read as round times, in seconds. */
    private val TICK_STEPS_S = longArrayOf(
        1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1_800, 3_600, 7_200, 14_400, 28_800,
    )

    /** The whole stretch from [firstMs] to [lastMs], its middle under the line. */
    fun overview(firstMs: Long, lastMs: Long): TimelineView =
        TimelineView((firstMs + lastMs) / 2.0, (lastMs - firstMs).coerceAtLeast(1L).toDouble())

    /** [view] held to the stretch: the line on the ride, no wider than all of it. */
    fun clamp(view: TimelineView, firstMs: Long, lastMs: Long): TimelineView {
        val full = (lastMs - firstMs).coerceAtLeast(1L).toDouble()
        return TimelineView(
            view.centerMs.coerceIn(firstMs.toDouble(), maxOf(firstMs, lastMs).toDouble()),
            view.spanMs.coerceIn(minOf(MIN_SPAN_MS, full), full),
        )
    }

    /** Slides by [dragFrac] of the chart's width. A drag to the right brings
     *  earlier ride to the line, like pulling a strip of paper. */
    fun pan(view: TimelineView, dragFrac: Float, firstMs: Long, lastMs: Long): TimelineView =
        clamp(view.copy(centerMs = view.centerMs - dragFrac * view.spanMs), firstMs, lastMs)

    /** The moment drawn at [frac] of the chart's width, held to the ride. */
    fun timeAt(view: TimelineView, frac: Float, firstMs: Long, lastMs: Long): Long =
        (view.startMs + frac * view.spanMs).roundToLong().coerceIn(firstMs, maxOf(firstMs, lastMs))

    /** Zooms by [factor] around the line. Above 1 zooms in. */
    fun zoom(view: TimelineView, factor: Float, firstMs: Long, lastMs: Long): TimelineView {
        if (!factor.isFinite() || factor <= 0f) return view
        return clamp(view.copy(spanMs = view.spanMs / factor), firstMs, lastMs)
    }

    /**
     * One time per sample of the ride, never running backwards.
     *
     * [elapsed] is parsed off the main thread, so it can be missing for the
     * first frames and after every live refresh. Until it lands the last good
     * times ([previous]) are carried on at one sample a second, which is the
     * recorder's rate, so a live chart does not jump on each refresh.
     */
    fun rideTimes(elapsed: LongArray, count: Int, previous: LongArray?): LongArray {
        if (elapsed.size == count && elapsed.any { it > 0L }) {
            var top = 0L
            return LongArray(count) { i -> maxOf(top, elapsed[i]).also { top = it } }
        }
        val known = previous?.size ?: 0
        val from = previous?.lastOrNull() ?: -1_000L
        return LongArray(count) { i -> if (i < known) previous!![i] else from + (i - known + 1) * 1_000L }
    }

    /** First index at or after [ms], or the size when there is none. */
    private fun lowerBound(times: LongArray, ms: Double): Int {
        var lo = 0
        var hi = times.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (times[mid] < ms) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** The samples to draw: those in view plus one each side, so the line
     *  reaches the chart's edges. */
    fun visible(times: LongArray, view: TimelineView): IntRange {
        if (times.isEmpty()) return IntRange.EMPTY
        val from = (lowerBound(times, view.startMs) - 1).coerceIn(0, times.lastIndex)
        val to = lowerBound(times, view.endMs).coerceIn(from, times.lastIndex)
        return from..to
    }

    /** The sample closest to [ms], or null without samples. */
    fun nearest(times: LongArray, ms: Double): Int? {
        if (times.isEmpty()) return null
        val right = lowerBound(times, ms).coerceAtMost(times.lastIndex)
        val left = (right - 1).coerceAtLeast(0)
        return if (abs(times[left] - ms) <= abs(times[right] - ms)) left else right
    }

    /** The value under the line, between its two samples. NaN where neither
     *  has one. */
    fun valueAt(times: LongArray, values: List<Float>, ms: Double): Float {
        if (times.isEmpty() || values.size != times.size) return Float.NaN
        val right = lowerBound(times, ms).coerceAtMost(times.lastIndex)
        val left = if (times[right] <= ms) right else (right - 1).coerceAtLeast(0)
        val a = values[left]
        val b = values[right]
        if (a.isNaN()) return b
        if (b.isNaN()) return a
        val gap = (times[right] - times[left]).toDouble()
        if (gap <= 0.0) return b
        return a + (b - a) * ((ms - times[left]) / gap).coerceIn(0.0, 1.0).toFloat()
    }

    /** [minAt] and [maxAt] are the samples the lowest and highest come from. */
    data class Stats(val min: Float, val avg: Float, val max: Float, val minAt: Int, val maxAt: Int)

    /**
     * Lowest, average and highest of what is in view, or null without data.
     *
     * Of several equal ones, such as every stop of a ride, [Stats.minAt] and
     * [Stats.maxAt] name the one closest to the line, so going to it twice
     * stays put.
     */
    fun stats(times: LongArray, values: List<Float>, view: TimelineView): Stats? {
        if (values.size != times.size) return null
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        var loAt = 0
        var hiAt = 0
        var sum = 0.0
        var n = 0
        fun closer(i: Int, than: Int) = abs(times[i] - view.centerMs) < abs(times[than] - view.centerMs)
        for (i in visible(times, view)) {
            // visible() takes one sample beyond each edge, for the line only.
            if (times[i] < view.startMs || times[i] > view.endMs) continue
            val v = values[i]
            if (v.isNaN()) continue
            if (v < lo || v == lo && closer(i, loAt)) { lo = v; loAt = i }
            if (v > hi || v == hi && closer(i, hiAt)) { hi = v; hiAt = i }
            sum += v
            n++
        }
        return if (n == 0) null else Stats(lo, (sum / n).toFloat(), hi, loAt, hiAt)
    }

    /**
     * How many samples share one drawn step once there are more than [target].
     * A power of two, so it holds still while the ride slides past instead of
     * changing with every sample that enters the view.
     */
    fun stride(count: Int, target: Int): Int {
        var s = 1
        while (count / s > target) s *= 2
        return s
    }

    /**
     * Calls [point] with the samples worth drawing, and [gap] where data is
     * missing. Strided, each step gives its lowest and highest sample, so a
     * peak is never skipped. Steps are counted from the start of the ride, not
     * of the view, or the line would shimmer while it is dragged.
     */
    inline fun forEachDrawn(
        values: List<Float>,
        range: IntRange,
        stride: Int,
        point: (Int) -> Unit,
        gap: () -> Unit,
    ) {
        if (range.isEmpty()) return
        var start = range.first / stride * stride
        while (start <= range.last) {
            var lo = -1
            var hi = -1
            for (i in start until minOf(start + stride, values.size)) {
                val v = values[i]
                if (v.isNaN()) continue
                if (lo < 0 || v < values[lo]) lo = i
                if (hi < 0 || v > values[hi]) hi = i
            }
            if (lo < 0) gap() else {
                point(minOf(lo, hi))
                if (lo != hi) point(maxOf(lo, hi))
            }
            start += stride
        }
    }

    /** Gridline spacing that puts at most [maxTicks] on the chart. */
    fun timeStepMs(spanMs: Double, maxTicks: Int): Long {
        val least = spanMs / maxTicks.coerceAtLeast(1)
        return (TICK_STEPS_S.firstOrNull { it * 1_000L >= least } ?: TICK_STEPS_S.last()) * 1_000L
    }

    /** Round values (1, 2 or 5 times a power of ten) between [min] and [max]. */
    fun valueTicks(min: Float, max: Float, target: Int): List<Float> {
        val range = (max - min).toDouble()
        if (!range.isFinite() || range <= 0.0) return emptyList()
        val raw = range / target.coerceAtLeast(1)
        val mag = 10.0.pow(floor(log10(raw)))
        val step = mag * when {
            raw / mag <= 1.0 -> 1
            raw / mag <= 2.0 -> 2
            raw / mag <= 5.0 -> 5
            else -> 10
        }
        val first = ceil(min / step).toLong()
        val last = floor(max / step).toLong()
        return (first..last).map { (it * step).toFloat() }
    }

    /** A scale of [DIVISIONS] equal round steps up from [start]. */
    data class Axis(val start: Float, val step: Float) {
        val end: Float get() = start + step * DIVISIONS

        fun fraction(v: Float): Float = (v - start) / (end - start)

        /** The number at gridline [i], counted from the bottom. */
        fun label(i: Int): String {
            val decimals = (0..2).firstOrNull { d ->
                val scaled = step * 10.0.pow(d)
                abs(scaled - scaled.roundToLong()) < 0.001 * scaled
            } ?: 3
            return chartNumber(start + step * i, decimals)
        }

        companion object {
            const val DIVISIONS = 5
        }
    }

    /**
     * The tightest [Axis] that holds [min] to [max], at least [minSpan] of it.
     * Zero is always on a gridline when it is in range. Every metric on the
     * combined graph gets one, so they can all share the same gridlines.
     */
    fun axis(min: Float, max: Float, minSpan: Float): Axis {
        val short = (minSpan - (max - min)).coerceAtLeast(0f)
        // Room to fill up goes above first, so a wheel at rest does not get a
        // scale with speeds below zero.
        val lo = (if (min >= 0f) (min - short / 2f).coerceAtLeast(0f) else min - short / 2f).toDouble()
        val hi = maxOf(max.toDouble(), lo + minSpan)
        var mag = 10.0.pow(floor(log10(((hi - lo) / Axis.DIVISIONS).coerceAtLeast(1e-6))))
        while (true) {
            for (nice in NICE_STEPS) {
                val step = nice * mag
                val start = floor(lo / step + 1e-6) * step
                if (start + step * Axis.DIVISIONS >= hi - step * 1e-6) return Axis(start.toFloat(), step.toFloat())
            }
            mag *= 10.0
        }
    }

    private val NICE_STEPS = doubleArrayOf(1.0, 1.2, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 8.0)

    /** Elapsed time as "4:05" or "1:04:05". */
    fun clock(ms: Double): String {
        val s = (ms / 1_000).toLong().coerceAtLeast(0L)
        fun two(v: Long) = v.toString().padStart(2, '0')
        val tail = "${two(s % 60)}"
        return if (s >= 3_600) "${s / 3_600}:${two(s % 3_600 / 60)}:$tail" else "${s / 60}:$tail"
    }
}

/**
 * The one timeline every trip chart and the map dot follow.
 *
 * Read [view] while drawing, or inside a derivedStateOf: it changes on every
 * frame of a drag, and reading it in the screen's own body would rebuild the
 * whole screen that often.
 */
@Stable
class TripTimelineState(private val scope: CoroutineScope) {

    private var moved by mutableStateOf<TimelineView?>(null)
    private var preview by mutableStateOf<TimelineView?>(null)
    private var fling: Job? = null

    /** False until the rider moves it: the whole ride, and no dot on the map. */
    val touched: Boolean get() = moved != null

    /** True while a flick runs on or a tapped moment slides to the line. */
    val running: Boolean get() = fling?.isActive == true

    /** What to show of a stretch running from [firstMs] to [lastMs]. */
    fun view(firstMs: Long, lastMs: Long): TimelineView =
        preview
            ?: moved?.let { ChartTimeline.clamp(it, firstMs, lastMs) }
            ?: ChartTimeline.overview(firstMs, lastMs)

    fun panBy(dragFrac: Float, firstMs: Long, lastMs: Long) {
        moved = ChartTimeline.pan(view(firstMs, lastMs), dragFrac, firstMs, lastMs)
    }

    fun zoomBy(factor: Float, firstMs: Long, lastMs: Long) {
        moved = ChartTimeline.zoom(view(firstMs, lastMs), factor, firstMs, lastMs)
    }

    /** Lets a flicked timeline run on and slow down. [velocityFrac] is in chart
     *  widths per second. */
    fun fling(velocityFrac: Float, firstMs: Long, lastMs: Long) {
        stop()
        fling = scope.launch {
            var last = 0f
            // Scaled up for the animation, whose stop threshold is in pixels.
            AnimationState(0f, velocityFrac * FLING_SCALE).animateDecay(exponentialDecay()) {
                val before = moved
                val step = value - last
                panBy(step / FLING_SCALE, firstMs, lastMs)
                last = value
                // Against an end of the ride: nothing left to run through. The
                // first frame has not moved yet, so it does not count.
                if (step != 0f && moved == before) cancelAnimation()
            }
        }
    }

    /** Slides [ms] to the line, at the zoom the rider is on. */
    fun goTo(ms: Long, firstMs: Long, lastMs: Long) {
        stop()
        val from = view(firstMs, lastMs)
        fling = scope.launch {
            animate(0f, 1f, animationSpec = tween(GO_TO_MS)) { f, _ ->
                moved = from.copy(centerMs = from.centerMs + (ms - from.centerMs) * f)
            }
        }
    }

    /** A finger down catches a running fling, on any chart. */
    fun stop() {
        fling?.cancel()
        fling = null
    }

    /** Shows [range] while a trim handle is dragged, null when it is let go. */
    fun preview(range: LongRange?) {
        stop()
        preview = range?.let { ChartTimeline.overview(it.first, it.last) }
    }

    /** All of the stretch again, the line staying on the moment being read. */
    fun showAll() {
        stop()
        moved = moved?.copy(spanMs = Double.MAX_VALUE)
    }

    /** Back to how the screen opened. */
    fun reset() {
        stop()
        moved = null
    }

    private companion object {
        const val FLING_SCALE = 1_000f
        const val GO_TO_MS = 300
    }
}
