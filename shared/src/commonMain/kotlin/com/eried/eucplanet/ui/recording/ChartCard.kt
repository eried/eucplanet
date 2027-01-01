package com.eried.eucplanet.ui.recording

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eried.eucplanet.platform.format
import com.eried.eucplanet.platform.stringResource
import com.eried.eucplanet.resources.*
import com.eried.eucplanet.ui.theme.AppThemeColors
import com.eried.eucplanet.ui.theme.appColors
import com.eried.eucplanet.util.GraphScale
import kotlin.math.abs
import kotlin.math.ceil

/** Plot area of a chart card. Shared with the loading skeleton. */
internal val CHART_PLOT_HEIGHT = 110.dp

/** The time strip under the plot. Shared with the loading skeleton. */
internal val CHART_AXIS_HEIGHT = 20.dp

/** Chart card inner padding. Shared with the loading skeleton. */
internal val CHART_CARD_PADDING = 12.dp

/** Gap between a chart's numbers and its plot. Shared with the skeleton. */
internal val CHART_TITLE_GAP = 8.dp

/** Line heights of a chart's two rows of numbers: title with the value at the
 *  line, then lowest, average and highest. Shared with the skeleton. */
internal val CHART_VALUE_LINE = 24.sp
internal val CHART_STATS_LINE = 16.sp

/** Above and below the second row, so its buttons are tall enough to hit. */
internal val CHART_STATS_PADDING = 6.dp

/** Drawn steps across a chart. The plot is about 1000 px wide, and each step
 *  draws its lowest and highest sample. */
internal const val DRAWN_STEPS = 600

/**
 * Optional secondary series drawn behind the main chart line. Used by the
 * speed chart to overlay external GPS speed (RaceBox) when available, with
 * NaN values treated as breaks in the line so missing samples don't pull
 * the curve down to zero. [label] names the series in the numbers above the
 * chart (e.g. "GPS", "Ext"); null = drawn but not listed there.
 */
data class ChartOverlay(
    val values: List<Float>,
    val color: Color,
    val label: String? = null,
    /** Dashed, for the compared trip drawn over this one. */
    val dashed: Boolean = false,
)

/**
 * Single-metric line chart card with a fixed line down the middle.
 *
 * Dragging sideways slides the ride under the line and two fingers zoom around
 * it. All the cards share one [timeline], so they and the map dot always show
 * the same moment. The value at the line is printed above the plot and its
 * time below, so nothing is hidden under a finger.
 *
 * NaN values in [values] are treated as gaps (the line breaks), so a trip CSV
 * that predates a column or has empty cells doesn't pull the curve to zero.
 *
 * When [regenColor] is non-null and the data crosses zero, the chart switches
 * to a bipolar two-colour split: the area + line above the zero baseline use
 * [color], everything below zero (regen braking, for the current chart) uses
 * [regenColor]. This mirrors the MetricGraph zero-baseline split on the
 * dashboard. Single-polarity data (no zero crossing) just draws the plain line.
 */
@Composable
fun ChartCard(
    title: String,
    values: List<Float>,
    color: Color,
    /** Elapsed ride time of each of [values], from ChartTimeline.rideTimes. */
    timesMs: LongArray,
    timeline: TripTimelineState,
    unitLabel: String,
    minSpan: Float,
    overlays: List<ChartOverlay> = emptyList(),
    regenColor: Color? = null,
    decimals: Int = 1,
    // Cap the y-axis at a realistic value (e.g. the speed chart passes the
    // spike-rejected sustained top speed) so one lone GPS/sensor spike doesn't
    // squash the whole ride into the floor. The spike then clips at the top,
    // and the highest value above the plot still gives the true maximum.
    axisMax: Float? = null,
    // The series the y-axis is measured from, when it differs from what is
    // drawn: the WHOLE ride's values, so trimming or zooming to a quiet
    // stretch does not restretch the chart around it. Null = measure what is
    // drawn, which is the same thing on an untrimmed trip.
    scaleValues: List<Float>? = null,
    /** Whole-ride overlay series, for the same reason as [scaleValues]. */
    scaleOverlays: List<List<Float>> = emptyList(),
    // The compared trip in Stacked view: its own band under this one, on the
    // same y-scale, index for index with [values]. Overlay view passes it in
    // [overlays] instead, dashed.
    compare: ChartOverlay? = null,
    /** The compared trip's whole series, so its range counts in the y-scale. */
    compareScale: List<Float>? = null,
) {
    if (values.isEmpty() || values.size != timesMs.size) return

    // Y-axis bounds include any overlay min/max so secondary lines stay on-scale.
    // NaN means "no data this row", so those rows never push the bounds.
    //
    // Measured from the whole ride ([scaleValues]) rather than from what is on
    // screen: zooming narrows TIME only. Zooming into a slow stretch used to
    // blow it up to full height, which made a pinch feel like it changed the
    // data rather than the view.
    var scanLo = Float.POSITIVE_INFINITY
    var scanHi = Float.NEGATIVE_INFINITY
    fun scan(vs: List<Float>) {
        for (v in vs) {
            if (v.isNaN()) continue
            if (v < scanLo) scanLo = v
            if (v > scanHi) scanHi = v
        }
    }
    scan(scaleValues ?: values)
    if (scaleValues != null) scaleOverlays.forEach { scan(it) }
    else overlays.forEach { scan(it.values) }
    // The compared trip counts too, in either view. Its top is kept apart so
    // [axisMax], which is this trip's cap, cannot clip the other trip flat.
    val compareSeries = compareScale ?: compare?.values
        ?: overlays.firstOrNull { it.dashed }?.values
    val compareHi = compareSeries?.let { vs ->
        var hi = Float.NEGATIVE_INFINITY
        for (v in vs) if (!v.isNaN() && v > hi) hi = v
        scan(vs)
        hi.takeIf { it.isFinite() }
    }
    val dataMin = if (scanLo.isFinite()) scanLo else 0f
    val dataMaxRaw = if (scanHi.isFinite()) scanHi else 0f
    // Axis upper bound: a caller-supplied realistic cap when given (never below
    // the data floor), otherwise the raw maximum as before.
    val dataMax = axisMax?.coerceAtLeast(dataMin)
        ?.let { cap -> if (compareHi != null) maxOf(cap, compareHi) else cap }
        ?: dataMaxRaw
    val bounds = GraphScale.pad(dataMin, dataMax, minSpan)

    val colors = MaterialTheme.appColors
    val textMeasurer = rememberTextMeasurer()
    // The gesture pointerInputs below are keyed on the timeline only and do not
    // restart when a live trip grows, so they read the times through this.
    val curTimes = rememberUpdatedState(timesMs)

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(modifier = Modifier.padding(CHART_CARD_PADDING)) {
            ChartNumbers(title, values, timesMs, timeline, color, unitLabel, decimals, regenColor, overlays, compare)

            Spacer(Modifier.height(CHART_TITLE_GAP))

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height((if (compare != null) CHART_PLOT_HEIGHT * 2 else CHART_PLOT_HEIGHT) + CHART_AXIS_HEIGHT)
                    .timelineTouch(timeline) { curTimes.value }
            ) {
                // Read here and not in the card's body: a drag changes it every
                // frame, and this way a frame is one redraw, not a rebuild.
                val view = timeline.view(timesMs.first(), timesMs.last())
                val w = size.width
                val plotH = size.height - CHART_AXIS_HEIGHT.toPx()
                // Stacked compare: this trip keeps the top band, the compared
                // one gets the bottom band, same scale, a small gap between.
                val bandGap = if (compare != null) 6.dp.toPx() else 0f
                val h = if (compare != null) (plotH - bandGap) / 2f else plotH
                val bandTop = h + bandGap
                val times = ChartTimes(view, timesMs, w, 72.dp.toPx())
                // Held to the plot, so a value above the (capped) axis clips at
                // the top edge instead of drawing outside.
                fun y(v: Float): Float = (h - (v - bounds.min) / bounds.range * h).coerceIn(0f, h)

                val shown = ChartTimeline.visible(timesMs, view)
                val stride = ChartTimeline.stride(shown.last - shown.first + 1, DRAWN_STEPS)
                fun segmentsOf(series: List<Float>, top: Float): List<Path> =
                    chartSegments(series, timesMs, shown, stride, times::x) { top + y(it) }

                // Grid: round values across, round times down.
                val grid = colors.textSecondary.copy(alpha = 0.22f)
                val valueTicks = ChartTimeline.valueTicks(bounds.min, bounds.max, 4)
                for (v in valueTicks) {
                    drawLine(grid, Offset(0f, y(v)), Offset(w, y(v)), strokeWidth = 1f)
                    if (compare != null) {
                        drawLine(grid, Offset(0f, bandTop + y(v)), Offset(w, bandTop + y(v)), strokeWidth = 1f)
                    }
                }
                for (t in times.ticks) drawLine(grid, Offset(times.x(t), 0f), Offset(times.x(t), plotH), strokeWidth = 1f)

                val line = Stroke(width = 1.5.dp.toPx())
                clipRect(0f, 0f, w, plotH) {
                    // Overlay series first so the main line draws on top.
                    overlays.forEach { overlay ->
                        val style = Stroke(
                            width = 1.dp.toPx(),
                            pathEffect = if (overlay.dashed)
                                PathEffect.dashPathEffect(floatArrayOf(10f, 6f)) else null,
                        )
                        segmentsOf(overlay.values, 0f).forEach { drawPath(it, overlay.color, style = style) }
                    }

                    val segments = segmentsOf(values, 0f)
                    if (regenColor != null && bounds.min < 0f && bounds.max > 0f) {
                        // Bipolar split at the zero baseline: the area closes
                        // down to the zero line, then each side is clipped into
                        // its own colour.
                        val zeroY = y(0f)
                        segments.forEach { seg ->
                            val fill = closedAt(seg, zeroY)
                            clipRect(0f, 0f, w, zeroY) {
                                drawPath(fill, color = color.copy(alpha = 0.18f))
                                drawPath(seg, color = color, style = line)
                            }
                            clipRect(0f, zeroY, w, h) {
                                drawPath(fill, color = regenColor.copy(alpha = 0.18f))
                                drawPath(seg, color = regenColor, style = line)
                            }
                        }
                        drawLine(color.copy(alpha = 0.4f), Offset(0f, zeroY), Offset(w, zeroY),
                            strokeWidth = 1.5f)
                    } else {
                        segments.forEach { seg ->
                            drawPath(closedAt(seg, h), color = color.copy(alpha = 0.10f))
                            drawPath(seg, color = color, style = line)
                        }
                    }

                    // Stacked compare band: the other trip, filled, on the same
                    // scale, NaN where it was not riding at this moment.
                    if (compare != null) {
                        segmentsOf(compare.values, bandTop).forEach { seg ->
                            drawPath(closedAt(seg, bandTop + h), color = compare.color.copy(alpha = 0.18f))
                            drawPath(seg, color = compare.color, style = line)
                        }
                    }
                }

                val small = TextStyle(fontSize = 10.sp, color = colors.textSecondary)
                // Value labels sit on their gridline inside the plot, so the
                // plot keeps the card's full width and the line its exact middle.
                val decimals = if (valueTicks.size > 1 && valueTicks[1] - valueTicks[0] < 1f) 1 else 0
                for (v in valueTicks) {
                    val label = textMeasurer.measure("%.${decimals}f".format(v), small)
                    // Centred on its line, held inside the plot, on a patch of
                    // the card's own color so the trace does not run through it.
                    val ly = (y(v) - label.size.height / 2f).coerceIn(0f, h - label.size.height)
                    drawRoundRect(
                        color = colors.surfaceVariant.copy(alpha = 0.8f),
                        topLeft = Offset(0f, ly),
                        size = Size(label.size.width + 8f, label.size.height.toFloat()),
                        cornerRadius = CornerRadius(6f, 6f),
                    )
                    drawText(label, topLeft = Offset(4f, ly))
                }

                if (compare != null) {
                    // Which band is which, in the corner like eucviewer.
                    val tagStyle = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    val tagA = textMeasurer.measure("A", tagStyle.copy(color = color))
                    val tagB = textMeasurer.measure("B", tagStyle.copy(color = compare.color))
                    drawText(tagA, topLeft = Offset(w - tagA.size.width - 2f, 0f))
                    drawText(tagB, topLeft = Offset(w - tagB.size.width - 2f, bandTop))
                }

                // The fixed line, a dot where each series meets it, and the
                // moment it stands on.
                val mid = w / 2f
                drawLine(colors.textPrimary.copy(alpha = 0.85f), Offset(mid, 0f), Offset(mid, plotH),
                    strokeWidth = 1.5.dp.toPx())
                fun dot(series: List<Float>, tint: Color, top: Float) {
                    val v = ChartTimeline.valueAt(timesMs, series, view.centerMs)
                    if (v.isNaN()) return
                    drawCircle(colors.surface, radius = 5.dp.toPx(), center = Offset(mid, top + y(v)))
                    drawCircle(tint, radius = 3.5.dp.toPx(), center = Offset(mid, top + y(v)))
                }
                overlays.forEach { dot(it.values, it.color, 0f) }
                val below = regenColor != null &&
                    ChartTimeline.valueAt(timesMs, values, view.centerMs) < 0f
                dot(values, if (below) regenColor else color, 0f)
                compare?.let { dot(it.values, it.color, bandTop) }

                drawTimes(times, plotH, colors, textMeasurer)
            }
        }
    }
}

/** Where each moment of [view] falls across a plot [width] wide, and the round
 *  times to mark on it, at least [tickGap] apart. */
internal class ChartTimes(val view: TimelineView, timesMs: LongArray, val width: Float, tickGap: Float) {
    fun x(ms: Long): Float = ((ms - view.startMs) / view.spanMs * width).toFloat()

    val ticks: List<Long> = buildList {
        val step = ChartTimeline.timeStepMs(view.spanMs, (width / tickGap).toInt())
        var t = ceil(maxOf(view.startMs, timesMs.first().toDouble()) / step).toLong() * step
        val end = minOf(view.endMs, timesMs.last().toDouble())
        while (t <= end) { add(t); t += step }
    }
}

/** The line of [series]. NaN values break it into segments, so empty CSV cells
 *  don't draw spurious connectors through the chart. */
internal fun chartSegments(
    series: List<Float>,
    timesMs: LongArray,
    shown: IntRange,
    stride: Int,
    x: (Long) -> Float,
    y: (Float) -> Float,
): List<Path> {
    if (series.size != timesMs.size) return emptyList()
    val out = mutableListOf<Path>()
    var segment: Path? = null
    ChartTimeline.forEachDrawn(
        series, shown, stride,
        point = { i ->
            val px = x(timesMs[i])
            val py = y(series[i])
            val seg = segment
            if (seg == null) out.add(Path().also { it.moveTo(px, py); segment = it })
            else seg.lineTo(px, py)
        },
        gap = { segment = null },
    )
    return out
}

/** The strip under the plot: the moment on the line, and the marked times. */
internal fun DrawScope.drawTimes(
    times: ChartTimes,
    plotH: Float,
    colors: AppThemeColors,
    textMeasurer: TextMeasurer,
) {
    val mid = times.width / 2f
    val now = textMeasurer.measure(
        ChartTimeline.clock(times.view.centerMs),
        TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary),
    )
    val pillW = now.size.width + 12.dp.toPx()
    val axisH = size.height - plotH
    val pillH = minOf(now.size.height + 2.dp.toPx(), axisH)
    drawRoundRect(
        color = colors.surface,
        topLeft = Offset(mid - pillW / 2f, plotH + (axisH - pillH) / 2f),
        size = Size(pillW, pillH),
        cornerRadius = CornerRadius(pillH / 2f, pillH / 2f),
    )
    drawText(now, topLeft = Offset(mid - now.size.width / 2f, plotH + (axisH - now.size.height) / 2f))

    val small = TextStyle(fontSize = 10.sp, color = colors.textSecondary)
    for (t in times.ticks) {
        val label = textMeasurer.measure(ChartTimeline.clock(t.toDouble()), small)
        val half = label.size.width / 2f
        val lx = times.x(t)
        // Left out where it would run off the card or into the pill.
        if (lx - half < 0f || lx + half > times.width) continue
        if (abs(lx - mid) < pillW / 2f + half + 4.dp.toPx()) continue
        drawText(label, topLeft = Offset(lx - half, plotH + (axisH - label.size.height) / 2f))
    }
}

/** A value as the cards print it: "--" for none, and no minus on a zero. */
internal fun chartNumber(v: Float?, decimals: Int): String {
    if (v == null || v.isNaN()) return "--"
    val s = "%.${decimals}f".format(v)
    return if (s.startsWith("-") && s.none { it in '1'..'9' }) s.drop(1) else s
}

/** How long a still finger takes to grab a chart, as on the metric graphs. */
private const val CHART_HOLD_MS = 300L

/** All a chart does under a finger. Double-tap goes back to the whole ride. */
@Composable
internal fun Modifier.timelineTouch(timeline: TripTimelineState, times: () -> LongArray): Modifier {
    val haptics = LocalHapticFeedback.current
    return this
        .pointerInput(timeline) { detectTapGestures(onDoubleTap = { timeline.reset() }) }
        .pointerInput(timeline) {
            timelineGestures(timeline, times) { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
        }
}

/** [segment] closed down (or up) to [baseY], for its filled area. */
private fun DrawScope.closedAt(segment: Path, baseY: Float): Path {
    val b = segment.getBounds()
    return Path().apply {
        addPath(segment)
        lineTo(b.right, baseY)
        lineTo(b.left, baseY)
        close()
    }
}

/**
 * A quick tap brings the moment under the finger to the line. One finger
 * sideways slides the timeline, two fingers zoom it. An up or down drag is left
 * alone, so the page still scrolls with a finger on a chart, unless the finger
 * was held still first: then the chart is grabbed ([onGrab]) and the page stays.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.timelineGestures(
    timeline: TripTimelineState,
    times: () -> LongArray,
    onGrab: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // A touch that catches a running timeline, or a scrolling page, only
        // stops it. It is not a tap on a moment.
        var tap = !timeline.running && !down.isConsumed
        timeline.stop()
        val velocity = VelocityTracker()
        velocity.addPointerInputChange(down)
        var moved = Offset.Zero
        var sliding = false
        var scrolling = false
        var pinched = false
        var heldMs = 0L
        while (true) {
            val event = if (sliding || scrolling || pinched) awaitPointerEvent() else {
                withTimeoutOrNull((CHART_HOLD_MS - heldMs).coerceAtLeast(1L)) { awaitPointerEvent() }
            }
            if (event == null) {
                tap = false
                sliding = true
                onGrab()
                continue
            }
            heldMs = event.changes.first().uptimeMillis - down.uptimeMillis
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) {
                // The lift counts too: it is what says the finger had stopped,
                // so a timeline held still stays where it was put.
                event.changes.firstOrNull()?.let {
                    velocity.addPointerInputChange(it)
                    // Already consumed means the touch was taken away, not lifted.
                    if (it.isConsumed) tap = false
                }
                break
            }
            val first = times().first()
            val last = times().last()
            if (pressed.size >= 2) {
                // Zoom only. Two fingers always drift a little, and sliding by
                // that drift would take the line off the moment being read.
                pinched = true
                val zoom = event.calculateZoom()
                if (zoom != 1f) timeline.zoomBy(zoom, first, last)
                event.changes.forEach { it.consume() }
                continue
            }
            val change = pressed.first()
            if (pinched) {
                // The finger left over from a pinch does nothing, rather than
                // jumping the timeline or scrolling the page.
                change.consume()
                continue
            }
            if (scrolling) continue
            val delta = change.position - change.previousPosition
            velocity.addPointerInputChange(change)
            if (!sliding) {
                moved += delta
                val slop = viewConfiguration.touchSlop
                when {
                    change.isConsumed -> scrolling = true
                    abs(moved.x) > slop && abs(moved.x) > abs(moved.y) -> sliding = true
                    abs(moved.y) > slop -> scrolling = true
                }
                if (sliding) change.consume()
                continue
            }
            timeline.panBy(delta.x / size.width, first, last)
            change.consume()
        }
        if (pinched) return@awaitEachGesture
        val first = times().first()
        val last = times().last()
        if (sliding) {
            timeline.fling(velocity.calculateVelocity().x / size.width, first, last)
        } else if (tap && !scrolling) {
            val at = ChartTimeline.timeAt(timeline.view(first, last), down.position.x / size.width, first, last)
            timeline.goTo(at, first, last)
        }
    }
}

/** Brings the lowest or highest of [values] in view to the line. Worked out on
 *  the tap, since what is printed may be a frame old. */
internal fun TripTimelineState.goToStat(timesMs: LongArray, values: List<Float>, pick: (ChartTimeline.Stats) -> Int) {
    val first = timesMs.first()
    val last = timesMs.last()
    ChartTimeline.stats(timesMs, values, view(first, last))?.let { goTo(timesMs[pick(it)], first, last) }
}

/** The look of a lowest or highest that can be tapped. */
@Composable
internal fun Modifier.chartStatButton(onClick: () -> Unit): Modifier = this
    .clip(RoundedCornerShape(8.dp))
    .background(MaterialTheme.appColors.textPrimary.copy(alpha = 0.08f))
    .clickable(role = Role.Button, onClick = onClick)

/** What [ChartNumbers] prints. Text rather than numbers, so a drag only
 *  rebuilds the row when something printed has changed. */
private data class ChartReading(
    val value: String,
    val negative: Boolean,
    val min: String,
    val avg: String,
    val max: String,
    val others: List<Pair<String, Color>>,
)

/** The value at the line, and the lowest, average and highest in view. A tap
 *  on the lowest or highest brings that moment to the line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChartNumbers(
    title: String,
    values: List<Float>,
    timesMs: LongArray,
    timeline: TripTimelineState,
    color: Color,
    unitLabel: String,
    decimals: Int,
    regenColor: Color?,
    overlays: List<ChartOverlay>,
    compare: ChartOverlay?,
) {
    val reading by remember(values, timesMs, timeline, unitLabel, decimals, overlays, compare) {
        derivedStateOf {
            val view = timeline.view(timesMs.first(), timesMs.last())
            val at = ChartTimeline.valueAt(timesMs, values, view.centerMs)
            val stats = ChartTimeline.stats(timesMs, values, view)
            fun num(v: Float?) = chartNumber(v, decimals)
            ChartReading(
                value = if (at.isNaN()) "--" else "${num(at)} $unitLabel",
                // By what is printed, so a rounded 0.00 is not colored as braking.
                negative = num(at).startsWith("-"),
                min = num(stats?.min),
                avg = num(stats?.avg),
                max = num(stats?.max),
                // Listed even without a reading at the line, so the card keeps
                // its height while the ride slides past a gap.
                others = (overlays + listOfNotNull(compare)).mapNotNull { o ->
                    val name = o.label ?: return@mapNotNull null
                    val v = ChartTimeline.valueAt(timesMs, o.values, view.centerMs)
                    val diff = if (v.isNaN() || at.isNaN()) "" else " (%+.${decimals}f)".format(v - at)
                    "$name ${num(v)}$diff" to o.color
                },
            )
        }
    }
    val colors = MaterialTheme.appColors
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title, fontSize = 13.sp, lineHeight = CHART_VALUE_LINE, color = colors.textSecondary,
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            reading.value, fontSize = 18.sp, lineHeight = CHART_VALUE_LINE,
            color = if (reading.negative && regenColor != null) regenColor else color,
            fontWeight = FontWeight.Bold, maxLines = 1,
        )
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        @Composable
        fun Stat(label: String, value: String, modifier: Modifier = Modifier) = Text(
            buildAnnotatedString {
                append("$label ")
                withStyle(SpanStyle(color = colors.textPrimary, fontWeight = FontWeight.Medium)) { append(value) }
            },
            fontSize = 11.sp, lineHeight = CHART_STATS_LINE, color = colors.textSecondary, maxLines = 1,
            modifier = modifier.padding(vertical = CHART_STATS_PADDING),
        )
        @Composable
        fun button(pick: (ChartTimeline.Stats) -> Int) = Modifier
            .chartStatButton { timeline.goToStat(timesMs, values, pick) }
            .padding(horizontal = 8.dp)
        Stat(stringResource(Res.string.metric_min), reading.min, button { it.minAt })
        Stat(stringResource(Res.string.metric_avg), reading.avg)
        Stat(stringResource(Res.string.metric_max), reading.max, button { it.maxAt })
        reading.others.forEach { (text, tint) ->
            Text(text, fontSize = 11.sp, lineHeight = CHART_STATS_LINE, color = tint,
                fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}
