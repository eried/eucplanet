package com.eried.eucplanet.ui.recording

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eried.eucplanet.platform.format
import com.eried.eucplanet.platform.stringResource
import com.eried.eucplanet.resources.*
import com.eried.eucplanet.ui.common.appMenuItemColors
import com.eried.eucplanet.ui.theme.appColors

/** Lines on the combined graph at once. Each has its own scale printed beside
 *  the plot, two a side, and a fifth would leave no room to read any. */
internal const val COMBINED_MAX = 4

/** What the combined graph shows until the rider picks. */
internal val COMBINED_DEFAULT = listOf("speed", "forwardG", "pwm")

/** Every metric the combined graph can draw, in the order it lists them. */
internal val COMBINED_KEYS: List<String> = CompareMetric.entries.flatMap {
    if (it == CompareMetric.SPEED) listOf(it.key, "forwardG") else listOf(it.key)
}

/** The metrics to draw: the rider's pick (or the default) cut to what this ride
 *  recorded, and never nothing while there is something to draw. */
internal fun combinedShown(saved: List<String>, available: List<String>): List<String> {
    val picked = saved.ifEmpty { COMBINED_DEFAULT }
    return available.filter { it in picked }.take(COMBINED_MAX).ifEmpty { available.take(1) }
}

/** Plot area of the combined graph. Shared with the loading skeleton. */
internal val COMBINED_PLOT_HEIGHT = 200.dp
internal val COMBINED_TITLE_HEIGHT = 32.dp

/** Between the rows of numbers, each as tall as a chart card's MIN and MAX. */
internal val COMBINED_ROW_GAP = 3.dp

/** One metric on the combined graph. */
data class CombinedLine(
    val key: String,
    val label: String,
    val unit: String,
    val color: Color,
    val values: List<Float>,
    val axis: ChartTimeline.Axis,
    val decimals: Int,
)

/**
 * Several metrics over the same stretch of ride, each on its own scale.
 *
 * All the scales share one set of gridlines, so a line across the plot is a
 * round number on every one of them. The numbers beside the plot take the
 * color of the line they belong to. Moves and zooms with the other cards.
 */
@Composable
fun CombinedChartCard(
    title: String,
    lines: List<CombinedLine>,
    /** Key to name of every metric this ride can show. */
    choices: List<Pair<String, String>>,
    onToggle: (String) -> Unit,
    timesMs: LongArray,
    timeline: TripTimelineState,
) {
    if (timesMs.isEmpty() || lines.any { it.values.size != timesMs.size }) return
    val colors = MaterialTheme.appColors
    val textMeasurer = rememberTextMeasurer(CHART_LABEL_CACHE)
    var onScreen by remember { mutableStateOf(true) }
    val curTimes = rememberUpdatedState(timesMs)

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(modifier = Modifier.padding(CHART_CARD_PADDING)) {
            Row(
                Modifier.fillMaxWidth().height(COMBINED_TITLE_HEIGHT),
                horizontalArrangement = Arrangement.spacedBy(LEGEND_GAP),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title, fontSize = 13.sp, color = colors.textSecondary, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(LEGEND_NAME),
                )
                listOf(Res.string.metric_min, Res.string.metric_max).forEach {
                    Text(
                        stringResource(it), fontSize = 11.sp, color = colors.textSecondary,
                        textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.weight(LEGEND_STAT),
                    )
                }
                Box(Modifier.weight(LEGEND_NOW), contentAlignment = Alignment.CenterEnd) {
                    MetricPicker(lines.map { it.key }, choices, onToggle)
                }
            }
            Legend(lines, timesMs, timeline)
            Spacer(Modifier.height(CHART_TITLE_GAP))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(COMBINED_PLOT_HEIGHT + CHART_AXIS_HEIGHT)
                    .whileOnScreen { onScreen = it }
                    .timelineTouch(timeline) { curTimes.value }
            ) {
                if (!onScreen) return@Canvas
                val view = timeline.view(timesMs.first(), timesMs.last())
                val w = size.width
                val plotH = size.height - CHART_AXIS_HEIGHT.toPx()
                val times = ChartTimes(view, timesMs, w, 72.dp.toPx())
                val shown = ChartTimeline.visible(timesMs, view)
                val stride = ChartTimeline.stride(shown.last - shown.first + 1, DRAWN_STEPS)
                fun y(axis: ChartTimeline.Axis, v: Float): Float =
                    (plotH - axis.fraction(v) * plotH).coerceIn(0f, plotH)

                val grid = colors.textSecondary.copy(alpha = 0.22f)
                val divisions = ChartTimeline.Axis.DIVISIONS
                for (i in 0..divisions) {
                    val gy = plotH * i / divisions
                    drawLine(grid, Offset(0f, gy), Offset(w, gy), strokeWidth = 1f)
                }
                for (t in times.ticks) drawLine(grid, Offset(times.x(t), 0f), Offset(times.x(t), plotH), strokeWidth = 1f)

                clipRect(0f, 0f, w, plotH) {
                    // Zero matters on a scale that has both signs: above is
                    // speeding up, below is braking.
                    lines.filter { it.axis.start < 0f && it.axis.end > 0f }.forEach {
                        drawLine(it.color.copy(alpha = 0.45f), Offset(0f, y(it.axis, 0f)), Offset(w, y(it.axis, 0f)),
                            strokeWidth = 1.dp.toPx())
                    }
                    // Last one first, so the first in the list ends up on top.
                    lines.asReversed().forEach { line ->
                        chartSegments(line.values, timesMs, shown, stride, times::x) { y(line.axis, it) }
                            .forEach { drawPath(it, line.color, style = Stroke(1.5.dp.toPx())) }
                    }
                }

                // The scales: first and third on the left, second and fourth on
                // the right, each as wide as its widest number.
                listOf(0, 1).forEach { side ->
                    var edge = 0f
                    lines.filterIndexed { i, _ -> i % 2 == side }.forEach { line ->
                        val style = TextStyle(fontSize = 10.sp, color = line.color, fontWeight = FontWeight.Medium)
                        val labels = (0..divisions).map { textMeasurer.measure(line.axis.label(it), style) }
                        val column = labels.maxOf { it.size.width } + 8f
                        labels.forEachIndexed { i, label ->
                            val ly = (plotH * (divisions - i) / divisions - label.size.height / 2f)
                                .coerceIn(0f, plotH - label.size.height)
                            val patch = label.size.width + 8f
                            val lx = if (side == 0) edge else w - edge - patch
                            drawRoundRect(
                                color = colors.surfaceVariant.copy(alpha = 0.8f),
                                topLeft = Offset(lx, ly),
                                size = Size(patch, label.size.height.toFloat()),
                                cornerRadius = CornerRadius(6f, 6f),
                            )
                            drawText(label, topLeft = Offset(lx + 4f, ly))
                        }
                        edge += column
                    }
                }

                val mid = w / 2f
                drawLine(colors.textPrimary.copy(alpha = 0.85f), Offset(mid, 0f), Offset(mid, plotH),
                    strokeWidth = 1.5.dp.toPx())
                lines.asReversed().forEach { line ->
                    val v = ChartTimeline.valueAt(timesMs, line.values, view.centerMs)
                    if (!v.isNaN()) {
                        drawCircle(colors.surface, radius = 5.dp.toPx(), center = Offset(mid, y(line.axis, v)))
                        drawCircle(line.color, radius = 3.5.dp.toPx(), center = Offset(mid, y(line.axis, v)))
                    }
                }
                drawTimes(times, plotH, colors, textMeasurer)
            }
        }
    }
}

/** One row of the numbers, as they are printed. */
private data class LegendReading(val min: String, val max: String, val now: String)

/** The columns of the numbers above the plot, and of the title row over them:
 *  name, lowest, highest, value at the line. */
private const val LEGEND_NAME = 1.3f
private const val LEGEND_STAT = 0.85f
private const val LEGEND_NOW = 1.15f
private val LEGEND_GAP = 6.dp

/** Each metric's lowest and highest in view and its value at the line, in fixed
 *  columns, so nothing moves about while the numbers change under a drag. A tap
 *  on a lowest or highest brings that moment to the line. */
@Composable
private fun Legend(lines: List<CombinedLine>, timesMs: LongArray, timeline: TripTimelineState) {
    val readings by remember(lines, timesMs, timeline) {
        derivedStateOf {
            val view = timeline.view(timesMs.first(), timesMs.last())
            lines.map { l ->
                val stats = ChartTimeline.stats(timesMs, l.values, view)
                LegendReading(
                    min = chartNumber(stats?.min, l.decimals),
                    max = chartNumber(stats?.max, l.decimals),
                    now = "${chartNumber(ChartTimeline.valueAt(timesMs, l.values, view.centerMs), l.decimals)} ${l.unit}",
                )
            }
        }
    }
    val colors = MaterialTheme.appColors
    val minLabel = stringResource(Res.string.metric_min)
    val maxLabel = stringResource(Res.string.metric_max)
    lines.forEachIndexed { i, line ->
        val reading = readings.getOrNull(i) ?: return@forEachIndexed
        @Composable
        fun RowScope.Stat(label: String, value: String, pick: (ChartTimeline.Stats) -> Int) = Text(
            value, fontSize = 12.sp, lineHeight = CHART_STATS_LINE, color = colors.textPrimary,
            fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 1,
            modifier = Modifier
                .weight(LEGEND_STAT)
                .chartStatButton { timeline.goToStat(timesMs, line.values, pick) }
                .semantics { contentDescription = "${line.label} $label $value ${line.unit}" }
                .padding(vertical = CHART_STATS_PADDING),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = COMBINED_ROW_GAP),
            horizontalArrangement = Arrangement.spacedBy(LEGEND_GAP),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(LEGEND_NAME), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(line.color, CircleShape))
                Text(
                    line.label, fontSize = 12.sp, lineHeight = CHART_STATS_LINE,
                    color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
            Stat(minLabel, reading.min) { it.minAt }
            Stat(maxLabel, reading.max) { it.maxAt }
            Text(
                reading.now, fontSize = 14.sp, lineHeight = CHART_STATS_LINE, color = line.color,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.End, maxLines = 1,
                modifier = Modifier.weight(LEGEND_NOW),
            )
        }
    }
}

/** Which metrics to draw. Stays open, since picking is rarely one tap. */
@Composable
private fun MetricPicker(on: List<String>, choices: List<Pair<String, String>>, onToggle: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.appColors
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(COMBINED_TITLE_HEIGHT)) {
            Icon(Icons.Default.Tune, contentDescription = stringResource(Res.string.trip_customize),
                tint = colors.textSecondary, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { (key, label) ->
                val picked = key in on
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = { onToggle(key) },
                    trailingIcon = {
                        if (picked) Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        else Spacer(Modifier.size(18.dp))
                    },
                    // Full, or the last one left: the row greys out.
                    enabled = if (picked) on.size > 1 else on.size < COMBINED_MAX,
                    colors = appMenuItemColors(),
                )
            }
        }
    }
}
