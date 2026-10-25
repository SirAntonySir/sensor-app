package com.bluewinglabs.sensorapp.ui.spirometry

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bluewinglabs.sensorapp.spirometry.analysis.FlowVolumeCurve
import com.bluewinglabs.sensorapp.spirometry.analysis.FlowVolumeMarkerKind
import com.bluewinglabs.sensorapp.spirometry.analysis.FlowVolumePoint
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** One curve on a [FlowVolumeChart]; markers are drawn for highlighted traces only. */
data class FlowVolumeTrace(val curve: FlowVolumeCurve, val label: String, val highlighted: Boolean = false)

/**
 * Clinical flow-volume loop: x = lung volume above RV (each attempt's FVC minus
 * exhaled volume), falling left to right — TLC on the left, RV (0) on the right;
 * y = flow (L/s), expiration upward, forced inspiration below the axis. [uncalibrated] adds a visible "unkalibriert"
 * badge — volumes then come from the interim k, not a calibrated box.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlowVolumeChart(traces: List<FlowVolumeTrace>, uncalibrated: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val highlight = colors.primary
    val muted = colors.outline
    val axis = colors.onSurfaceVariant
    val grid = colors.outlineVariant
    val badge = colors.error
    val measurer = rememberTextMeasurer()
    val tickStyle = TextStyle(fontSize = 10.sp, color = axis)
    val markerStyle = TextStyle(fontSize = 10.sp, color = highlight, fontWeight = FontWeight.Medium)
    val badgeStyle = TextStyle(fontSize = 11.sp, color = badge, fontWeight = FontWeight.Bold)

    Column(modifier) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.1f)) {
            Canvas(Modifier.matchParentSize()) {
                val points = traces.flatMap { it.curve.expiratory + it.curve.inspiratory }
                if (points.isEmpty()) return@Canvas
                // Largest lung volume above RV; an inspiration ending past TLC reaches beyond FVC.
                val maxLung = traces.maxOf { tr ->
                    (tr.curve.expiratory + tr.curve.inspiratory).maxOf { tr.curve.metrics.fvcL - it.volumeL }
                }.coerceAtLeast(1.0)
                val xStep = niceStep(maxLung)
                val minFlow = points.minOf { it.flowLs }.coerceAtMost(0.0)
                val yStep = niceStep(points.maxOf { it.flowLs } - minFlow)
                // Inspiration is usually far smaller than expiration: give it its own,
                // finer step so the axis ends just below the data instead of a full yStep.
                // ...but at least half a step, or a tiny dip puts "-0,2" on top of "0".
                val yStepNeg = niceStep(-minFlow * 2.5).coerceIn(yStep / 2, yStep)
                val xMax = ceil(maxLung / xStep).coerceAtLeast(1.0) * xStep
                val yMax = ceil(points.maxOf { it.flowLs } / yStep).coerceAtLeast(1.0) * yStep
                val yMin = floor(minFlow / yStepNeg) * yStepNeg

                val left = 40.dp.toPx()
                val right = size.width - 12.dp.toPx()
                val top = 20.dp.toPx()
                val bottom = size.height - 34.dp.toPx()

                // Lung volume -> pixel: xMax on the left, 0 (RV) on the right.
                fun px(lungL: Double) = (left + ((xMax - lungL) / xMax) * (right - left)).toFloat()
                fun py(f: Double) = (bottom - (f - yMin) / (yMax - yMin) * (bottom - top)).toFloat()

                // Grid + tick labels
                var x = 0.0
                while (x <= xMax + 1e-9) {
                    drawLine(grid, Offset(px(x), top), Offset(px(x), bottom), 1f)
                    val t = measurer.measure(tick(x, xStep), tickStyle)
                    drawText(t, topLeft = Offset(px(x) - t.size.width / 2f, bottom + 4.dp.toPx()))
                    x += xStep
                }
                fun yTick(y: Double, step: Double) {
                    drawLine(grid, Offset(left, py(y)), Offset(right, py(y)), 1f)
                    val t = measurer.measure(tick(y, step), tickStyle)
                    drawText(t, topLeft = Offset(left - t.size.width - 4.dp.toPx(), py(y) - t.size.height / 2f))
                }
                var y = 0.0
                while (y <= yMax + 1e-9) {
                    yTick(y, yStep)
                    y += yStep
                }
                y = -yStepNeg
                while (y >= yMin - 1e-9) {
                    yTick(y, yStepNeg)
                    y -= yStepNeg
                }
                // Flow zero line and the flow axis on the left.
                drawLine(axis, Offset(left, py(0.0)), Offset(right, py(0.0)), 2f)
                drawLine(axis, Offset(left, top), Offset(left, bottom), 2f)
                val xTitle = measurer.measure("Volumen (L)", tickStyle)
                drawText(xTitle, topLeft = Offset(right - xTitle.size.width, size.height - xTitle.size.height))
                drawText(measurer.measure("Fluss (L/s)", tickStyle), topLeft = Offset(0f, 0f))

                // Muted curves first so the highlighted one is on top.
                traces.sortedBy { it.highlighted }.forEach { tr ->
                    val color = if (tr.highlighted) highlight else muted
                    val width = (if (tr.highlighted) 3.dp else 1.5.dp).toPx()
                    val fvc = tr.curve.metrics.fvcL
                    drawCurve(tr.curve.expiratory, color, width, { px(fvc - it) }, ::py)
                    drawCurve(tr.curve.inspiratory, color, width, { px(fvc - it) }, ::py)
                }

                val placed = mutableListOf<Rect>()
                traces.filter { it.highlighted }.forEach { tr ->
                    tr.curve.markers.forEach { mk ->
                        val c = Offset(px(tr.curve.metrics.fvcL - mk.volumeL), py(mk.flowLs))
                        if (mk.kind == FlowVolumeMarkerKind.FEV1) {
                            // FEV1 is a volume: dashed drop line to the volume axis.
                            drawLine(
                                highlight,
                                c,
                                Offset(c.x, py(0.0)),
                                1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
                            )
                        }
                        drawCircle(colors.surface, 5.dp.toPx(), c)
                        drawCircle(highlight, 5.dp.toPx(), c, style = Stroke(2.dp.toPx()))
                        val label = measurer.measure(markerLabel(mk.kind), markerStyle)
                        val w = label.size.width.toFloat()
                        val h = label.size.height.toFloat()
                        val gap = 6.dp.toPx()
                        // Close markers (PEF/MEF75, MEF25/FEV1) collide: first free slot wins.
                        val slot = listOf(
                            Offset(c.x + gap, c.y - h - 2f),
                            Offset(c.x + gap, c.y + 2f),
                            Offset(c.x - gap - w, c.y - h - 2f),
                            Offset(c.x - gap - w, c.y + 2f),
                        ).map { Rect(it, Size(w, h)) }
                            .firstOrNull { r -> r.right <= size.width && r.top >= 0f && placed.none { it.overlaps(r) } }
                            ?: Rect(Offset(c.x + gap, c.y - h - 2f), Size(w, h))
                        placed += slot
                        drawRect(colors.surface.copy(alpha = 0.8f), slot.topLeft, slot.size)
                        drawText(label, topLeft = slot.topLeft)
                    }
                }

                if (uncalibrated) {
                    val t = measurer.measure("unkalibriert", badgeStyle)
                    drawText(t, topLeft = Offset(right - t.size.width, 0f))
                }
            }
        }
        if (traces.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                traces.forEach { tr ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Canvas(Modifier.size(width = 16.dp, height = 4.dp)) {
                            drawRect(if (tr.highlighted) highlight else muted)
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            tr.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (tr.highlighted) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawCurve(
    pts: List<FlowVolumePoint>,
    color: Color,
    width: Float,
    px: (exhaledL: Double) -> Float,
    py: (Double) -> Float,
) {
    if (pts.size < 2) return
    val path = Path()
    pts.forEachIndexed { i, p ->
        if (i == 0) path.moveTo(px(p.volumeL), py(p.flowLs)) else path.lineTo(px(p.volumeL), py(p.flowLs))
    }
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun markerLabel(kind: FlowVolumeMarkerKind) = when (kind) {
    FlowVolumeMarkerKind.PEF -> "PEF"
    FlowVolumeMarkerKind.MEF75 -> "MEF75"
    FlowVolumeMarkerKind.MEF50 -> "MEF50"
    FlowVolumeMarkerKind.MEF25 -> "MEF25"
    FlowVolumeMarkerKind.FEV1 -> "FEV1"
}

/** 1/2/5 × 10^n step giving roughly five ticks over [range]. */
private fun niceStep(range: Double): Double {
    val raw = (range / 5.0).coerceAtLeast(1e-3)
    val mag = 10.0.pow(floor(log10(raw)))
    val norm = raw / mag
    return mag * when {
        norm <= 1.0 -> 1.0
        norm <= 2.0 -> 2.0
        norm <= 5.0 -> 5.0
        else -> 10.0
    }
}

private fun tick(v: Double, step: Double): String {
    if (abs(v) < 1e-9) return "0"
    if (step >= 1.0 && step % 1.0 == 0.0) return v.roundToInt().toString()
    return ((v * 10).roundToInt() / 10.0).toString().replace('.', ',')
}
