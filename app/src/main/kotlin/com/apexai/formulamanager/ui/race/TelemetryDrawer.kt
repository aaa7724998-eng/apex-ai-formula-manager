package com.apexai.formulamanager.ui.race

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.apexai.formulamanager.engine.HudDriverRow
import com.apexai.formulamanager.ui.theme.ApexColors
import com.apexai.simcore.ai.StrategyGenomePhysics
import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.StrategyGenome
import kotlin.math.abs

/**
 * Right-side semi-transparent overlay Telemetry Drawer bound 100% to live physics data:
 * - Tyre Temp & Wear curves
 * - Lap Time comparison vs leader
 * - Live Throttle & Brake trace
 * - 16-sector Track Apex-Cut / Lateral Offset heatmap
 * - 8D Strategy Genome breakdown & Cross-Season Growth line chart
 */
@Composable
fun TelemetryDrawer(
    selectedRow: HudDriverRow,
    leaderRow: HudDriverRow?,
    driverModel: Driver?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .width(305.dp)
            .fillMaxHeight()
            .background(ApexColors.SurfaceOverlay, RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp))
            .border(1.dp, ApexColors.Border, RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "P${selectedRow.position} ${selectedRow.driverCode}",
                        color = ApexColors.Cyan,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = selectedRow.teamShort,
                        color = ApexColors.parseHex(selectedRow.teamColorHex),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = driverModel?.let { StrategyGenomePhysics.classifyArchetype(it) } ?: selectedRow.driverName,
                    color = ApexColors.TextSecondary,
                    fontSize = 10.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(ApexColors.SurfaceElevated)
                    .clickable(onClick = onClose)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("CLOSE", color = ApexColors.TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Live KPI strip
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MiniKpi("SPD", "${selectedRow.speedKmh.toInt()}", "km/h", ApexColors.Cyan, Modifier.weight(1f))
            MiniKpi(
                "TYRE",
                "${selectedRow.tyreTempC.toInt()}°",
                "${((1f - selectedRow.tyreWear) * 100).toInt()}%",
                ApexColors.tyreColor(selectedRow.compound),
                Modifier.weight(1f)
            )
            MiniKpi("FUEL", "%.1f".format(selectedRow.fuelKg), "kg", ApexColors.Amber, Modifier.weight(1f))
            MiniKpi("ERS", "${(selectedRow.ersCharge * 100).toInt()}%", if (selectedRow.drsActive) "DRS" else "CHG", ApexColors.NeonGreen, Modifier.weight(1f))
        }

        // 1. Live Throttle & Brake Trace
        ChartCard(title = "THROTTLE (GREEN) / BRAKE (RED)") {
            DualTraceChart(
                seriesA = selectedRow.throttleTrace,
                seriesB = selectedRow.brakeTrace,
                colorA = ApexColors.NeonGreen,
                colorB = ApexColors.Crimson,
                minVal = 0f,
                maxVal = 1f,
                modifier = Modifier.fillMaxWidth().height(54.dp)
            )
        }

        // 2. Tyre Temp & Wear Curves
        ChartCard(title = "TYRE TEMP (AMBER) / WEAR (CYAN)") {
            val tempNorm = FloatArray(selectedRow.tyreTempTrace.size) { ((selectedRow.tyreTempTrace[it] - 30f) / 115f).coerceIn(0f, 1f) }
            DualTraceChart(
                seriesA = tempNorm,
                seriesB = selectedRow.tyreWearTrace,
                colorA = ApexColors.Amber,
                colorB = ApexColors.Cyan,
                minVal = 0f,
                maxVal = 1f,
                modifier = Modifier.fillMaxWidth().height(52.dp)
            )
        }

        // 3. Lap Time Trend vs Leader
        ChartCard(title = "LAP TIMES (YOU: CYAN | P1: AMBER)") {
            LapComparisonChart(
                driverLaps = selectedRow.lapHistory.map { it.lapTimeSeconds.toFloat() },
                leaderLaps = leaderRow?.lapHistory?.map { it.lapTimeSeconds.toFloat() }.orEmpty(),
                modifier = Modifier.fillMaxWidth().height(56.dp)
            )
        }

        // 4. 16-Sector Apex-Cut / Lateral Offset Heatmap
        ChartCard(title = "16-SECTOR APEX OFFSET HEATMAP (L ↔ R)") {
            SectorOffsetHeatmap(
                offsets = selectedRow.sectorOffsets,
                modifier = Modifier.fillMaxWidth().height(26.dp)
            )
        }

        // 5. 8D Strategy Genome Bars
        ChartCard(title = "8D EVOLVABLE STRATEGY GENOME") {
            val arr = selectedRow.genome.toFloatArray()
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                for (i in arr.indices) {
                    val v = arr[i]
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = StrategyGenome.DIMENSION_NAMES[i],
                            color = ApexColors.TextSecondary,
                            fontSize = 9.sp,
                            modifier = Modifier.width(82.dp)
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(7.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(ApexColors.Background)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(v.coerceIn(0.03f, 1f))
                                    .fillMaxHeight()
                                    .background(if (v >= 0.62f) ApexColors.Amber else ApexColors.Cyan)
                            )
                        }
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "%.2f".format(v),
                            color = ApexColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            modifier = Modifier.width(26.dp)
                        )
                    }
                }
            }
        }

        // 6. Cross-Race / Season Evolution Reward Curve
        val history = driverModel?.genomeHistory.orEmpty()
        if (history.size >= 2) {
            ChartCard(title = "AI EVOLUTION REWARD HISTORY (${history.size} RACES)") {
                SingleLineChart(
                    values = history.map { it.reward.toFloat() },
                    color = ApexColors.Purple,
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                )
            }
        }
    }
}

@Composable
private fun MiniKpi(label: String, value: String, sub: String, accent: Color, modifier: Modifier) {
    Column(
        modifier = modifier
            .background(ApexColors.SurfaceElevated, RoundedCornerShape(6.dp))
            .padding(vertical = 4.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = ApexColors.TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold)
        Text(value, color = accent, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(sub, color = ApexColors.TextSecondary, fontSize = 8.sp)
    }
}

@Composable
private fun ChartCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0x99161D2A), RoundedCornerShape(8.dp))
            .border(1.dp, ApexColors.Border.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(title, color = ApexColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun DualTraceChart(
    seriesA: FloatArray,
    seriesB: FloatArray,
    colorA: Color,
    colorB: Color,
    minVal: Float,
    maxVal: Float,
    modifier: Modifier
) {
    Canvas(modifier = modifier.background(ApexColors.Background, RoundedCornerShape(4.dp))) {
        val w = size.width
        val h = size.height
        val range = (maxVal - minVal).coerceAtLeast(0.001f)
        // Midline
        drawLine(ApexColors.Border, Offset(0f, h * 0.5f), Offset(w, h * 0.5f), strokeWidth = 1f)

        fun drawSeries(arr: FloatArray, color: Color) {
            if (arr.size < 2) return
            val path = Path()
            val stepX = w / (arr.size - 1).toFloat()
            for (i in arr.indices) {
                val x = i * stepX
                val norm = ((arr[i] - minVal) / range).coerceIn(0f, 1f)
                val y = h - 3f - norm * (h - 6f)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color = color, style = Stroke(width = 2f))
        }
        drawSeries(seriesA, colorA)
        drawSeries(seriesB, colorB)
    }
}

@Composable
private fun LapComparisonChart(
    driverLaps: List<Float>,
    leaderLaps: List<Float>,
    modifier: Modifier
) {
    Canvas(modifier = modifier.background(ApexColors.Background, RoundedCornerShape(4.dp))) {
        val all = driverLaps + leaderLaps
        if (all.size < 2) return@Canvas
        val minT = all.min() - 0.5f
        val maxT = all.max() + 0.5f
        val range = (maxT - minT).coerceAtLeast(0.5f)
        val count = maxOf(driverLaps.size, leaderLaps.size, 2)
        val stepX = size.width / (count - 1).toFloat()

        fun drawLaps(laps: List<Float>, color: Color) {
            if (laps.size < 2) return
            val path = Path()
            laps.forEachIndexed { idx, t ->
                val x = idx * stepX
                val y = size.height - 4f - ((t - minT) / range) * (size.height - 8f)
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color = color, style = Stroke(width = 2f))
        }
        drawLaps(leaderLaps, ApexColors.Amber)
        drawLaps(driverLaps, ApexColors.Cyan)
    }
}

@Composable
private fun SectorOffsetHeatmap(offsets: FloatArray, modifier: Modifier) {
    Canvas(modifier = modifier.background(ApexColors.Background, RoundedCornerShape(4.dp))) {
        if (offsets.isEmpty()) return@Canvas
        val cellW = size.width / offsets.size.toFloat()
        for (i in offsets.indices) {
            val v = (offsets[i] / 5.5f).coerceIn(-1f, 1f)
            val color = when {
                abs(v) < 0.15f -> Color(0xFF283448)
                v < 0f -> ApexColors.Cyan.copy(alpha = (0.25f + abs(v) * 0.75f).coerceIn(0.2f, 1f))
                else -> ApexColors.Amber.copy(alpha = (0.25f + abs(v) * 0.75f).coerceIn(0.2f, 1f))
            }
            drawRect(
                color = color,
                topLeft = Offset(i * cellW + 1f, 2f),
                size = Size((cellW - 2f).coerceAtLeast(2f), size.height - 4f)
            )
        }
    }
}

@Composable
private fun SingleLineChart(values: List<Float>, color: Color, modifier: Modifier) {
    Canvas(modifier = modifier.background(ApexColors.Background, RoundedCornerShape(4.dp))) {
        if (values.size < 2) return@Canvas
        val mn = values.min()
        val mx = values.max()
        val range = (mx - mn).coerceAtLeast(0.5f)
        val stepX = size.width / (values.size - 1).toFloat()
        val path = Path()
        values.forEachIndexed { idx, v ->
            val x = idx * stepX
            val y = size.height - 4f - ((v - mn) / range) * (size.height - 8f)
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color = color, style = Stroke(width = 2.2f))
    }
}
