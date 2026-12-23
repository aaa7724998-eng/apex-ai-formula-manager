package com.apexai.formulamanager.ui.race

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.apexai.formulamanager.engine.LiveRaceController
import com.apexai.formulamanager.engine.RenderSnapshot
import com.apexai.formulamanager.platform.ThermalTier
import com.apexai.formulamanager.ui.theme.ApexColors
import com.apexai.simcore.model.FlagStatus
import com.apexai.simcore.model.TyreCompound
import com.apexai.simcore.track.TrackSplineLut
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 120Hz Draw-Phase interpolated 2D top-down race track renderer.
 * Reads frameClock ONLY inside Canvas { } draw scope so outer Compose trees NEVER recompose at 120Hz.
 * Supports pan/zoom gestures, Follow Selected Driver vs Full Circuit Overview, dynamic wet sheen,
 * drying racing line groove, DRS zones, pit lane, and thermal-aware particle scaling.
 */
@Composable
fun Track2DCanvas(
    controller: LiveRaceController,
    trackLut: TrackSplineLut,
    selectedDriverId: String?,
    followSelected: Boolean,
    thermalTier: ThermalTier,
    modifier: Modifier = Modifier
) {
    // Updated at display refresh rate (120Hz) and ONLY read inside Canvas draw scope!
    val frameNanosState = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { ns -> frameNanosState.longValue = ns }
        }
    }

    var userZoom by remember { mutableFloatStateOf(1.0f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }

    // Reset manual pan when toggling Follow mode
    LaunchedEffect(followSelected) {
        if (followSelected) {
            panX = 0f
            panY = 0f
        }
    }

    // Precompute immutable track vector paths once per circuit
    val geometry = remember(trackLut) { buildTrackPaths(trackLut) }

    // Reusable Android Paint for driver code labels (zero alloc per frame)
    val labelPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 20f
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
            textAlign = android.graphics.Paint.Align.CENTER
        }
    }
    val labelBgPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(190, 11, 14, 20)
            style = android.graphics.Paint.Style.FILL
        }
    }

    // Precompute deterministic rain drop offsets
    val rainSeeds = remember {
        FloatArray(90) { i -> ((i * 73) % 97) / 97f }
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    userZoom = (userZoom * zoom).coerceIn(0.75f, 4.5f)
                    panX += pan.x
                    panY += pan.y
                }
            }
    ) {
        // Trigger redraw strictly inside Draw Phase (NO outer recomposition!)
        val frameNs = frameNanosState.longValue
        val snap = controller.activeRenderSnapshot
        val alpha = snap.alpha

        val w = size.width
        val h = size.height
        val trackW = (geometry.maxX - geometry.minX).coerceAtLeast(100f)
        val trackH = (geometry.maxY - geometry.minY).coerceAtLeast(100f)
        val fitScale = min((w * 0.78f) / trackW, (h * 0.76f) / trackH)

        val baseScale = if (followSelected) fitScale * 2.35f * userZoom else fitScale * userZoom
        val worldCenterX = if (followSelected && selectedDriverId != null) {
            val idx = snap.driverIds.indexOf(selectedDriverId)
            if (idx >= 0) {
                RenderSnapshot.interpolateCoord(snap.prevX[idx], snap.currX[idx], alpha)
            } else {
                (geometry.minX + geometry.maxX) * 0.5f
            }
        } else {
            (geometry.minX + geometry.maxX) * 0.5f
        }
        val worldCenterY = if (followSelected && selectedDriverId != null) {
            val idx = snap.driverIds.indexOf(selectedDriverId)
            if (idx >= 0) {
                RenderSnapshot.interpolateCoord(snap.prevY[idx], snap.currY[idx], alpha)
            } else {
                (geometry.minY + geometry.maxY) * 0.5f
            }
        } else {
            (geometry.minY + geometry.maxY) * 0.5f
        }

        val screenCx = w * 0.5f + panX
        val screenCy = h * 0.5f + panY

        fun toScreenX(wx: Float): Float = screenCx + (wx - worldCenterX) * baseScale
        fun toScreenY(wy: Float): Float = screenCy + (wy - worldCenterY) * baseScale

        // Background canvas
        drawRect(ApexColors.Background)

        // Subtle tactical telemetry grid
        val gridSpacing = 72f
        val gridColor = Color(0xFF141B28)
        var gx = 0f
        while (gx < w) {
            drawLine(gridColor, Offset(gx, 0f), Offset(gx, h), strokeWidth = 1f)
            gx += gridSpacing
        }
        var gy = 0f
        while (gy < h) {
            drawLine(gridColor, Offset(0f, gy), Offset(w, gy), strokeWidth = 1f)
            gy += gridSpacing
        }

        // Flag status edge glow
        if (snap.flagStatus != FlagStatus.GREEN && !thermalTier.disableGlow) {
            val flagColor = when (snap.flagStatus) {
                FlagStatus.SC -> ApexColors.Amber
                FlagStatus.VSC -> Color(0xFFFFD54F)
                FlagStatus.YELLOW -> ApexColors.Amber
                FlagStatus.GREEN -> Color.Transparent
            }
            drawRect(
                color = flagColor.copy(alpha = 0.28f),
                style = Stroke(width = 14f)
            )
        }

        // Build screen-transformed track matrix via drawContext canvas transform
        val roadStrokePx = max(trackLut.definition.widthMeters.toFloat() * baseScale * 1.45f, 12f)
        val nCanvas = drawContext.canvas.nativeCanvas
        nCanvas.save()
        nCanvas.translate(screenCx, screenCy)
        nCanvas.scale(baseScale, baseScale)
        nCanvas.translate(-worldCenterX, -worldCenterY)

        val roadWorldW = max(trackLut.definition.widthMeters.toFloat() * 1.45f, 14f / baseScale)
        val kerbWorldW = roadWorldW * 1.24f
        val wetAlpha = snap.trackWetness.coerceIn(0f, 1f)
        val dryLineAlpha = snap.racingLineDryness.coerceIn(0f, 1f)

        // Outer track runoff / ambient halo
        drawPath(
            path = geometry.centerPath,
            color = Color(0xFF1C2434),
            style = Stroke(width = roadWorldW * 1.68f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // Alternating kerb shoulder border
        drawPath(
            path = geometry.centerPath,
            color = Color(0xFF39465E),
            style = Stroke(width = kerbWorldW, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // Pit lane ribbon
        drawPath(
            path = geometry.pitPath,
            color = Color(0xFF252D3D),
            style = Stroke(width = roadWorldW * 0.52f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // Main asphalt surface (shifts cooler blue-slate as wetness rises)
        val asphaltColor = Color(
            red = 0.14f - wetAlpha * 0.05f,
            green = 0.16f - wetAlpha * 0.03f,
            blue = 0.21f + wetAlpha * 0.11f
        )
        drawPath(
            path = geometry.centerPath,
            color = asphaltColor,
            style = Stroke(width = roadWorldW, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // Wet sheen reflection when raining/damp
        if (wetAlpha > 0.08f) {
            drawPath(
                path = geometry.centerPath,
                color = ApexColors.RainBlue.copy(alpha = wetAlpha * 0.22f),
                style = Stroke(width = roadWorldW * 0.90f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            // Visible drying racing line groove when cars clear water
            if (dryLineAlpha > 0.15f) {
                drawPath(
                    path = geometry.centerPath,
                    color = Color(0xFF1C212B).copy(alpha = dryLineAlpha * 0.65f),
                    style = Stroke(width = roadWorldW * 0.34f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        } else {
            // Subtle rubbered-in dry racing groove
            drawPath(
                path = geometry.centerPath,
                color = Color(0xFF11151E).copy(alpha = 0.45f),
                style = Stroke(width = roadWorldW * 0.28f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        // DRS zones highlighted in neon green along edge
        for (drsPath in geometry.drsPaths) {
            drawPath(
                path = drsPath,
                color = ApexColors.NeonGreen.copy(alpha = 0.72f),
                style = Stroke(width = roadWorldW * 0.16f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        // Start / Finish chequered bar
        val sfX0 = geometry.sfX - geometry.sfNx * (roadWorldW * 0.55f)
        val sfY0 = geometry.sfY - geometry.sfNy * (roadWorldW * 0.55f)
        val sfX1 = geometry.sfX + geometry.sfNx * (roadWorldW * 0.55f)
        val sfY1 = geometry.sfY + geometry.sfNy * (roadWorldW * 0.55f)
        drawLine(
            color = Color.White,
            start = Offset(sfX0, sfY0),
            end = Offset(sfX1, sfY1),
            strokeWidth = 6f / baseScale
        )
        nCanvas.restore()

        // Draw cars in screen space for crisp labels, DRS glows, tyre dots & constant minimum hit visibility
        val carLen = max(roadStrokePx * 0.78f, 16f).coerceAtMost(32f)
        val carWid = carLen * 0.44f
        val compounds = TyreCompound.entries

        for (i in 0 until snap.carCount) {
            val wx = RenderSnapshot.interpolateCoord(snap.prevX[i], snap.currX[i], alpha)
            val wy = RenderSnapshot.interpolateCoord(snap.prevY[i], snap.currY[i], alpha)
            val headingRad = RenderSnapshot.interpolateAngle(snap.prevHeading[i], snap.currHeading[i], alpha)
            val sx = toScreenX(wx)
            val sy = toScreenY(wy)
            if (sx < -60f || sx > w + 60f || sy < -60f || sy > h + 60f) continue

            val isSelected = snap.driverIds[i] == selectedDriverId
            val isDnf = snap.dnf[i]
            val bodyColor = if (isDnf) Color(0xFF555B66) else Color(snap.teamColorArgb[i])
            val headingDeg = (headingRad * 180.0 / PI).toFloat()

            // Selected driver telemetry halo
            if (isSelected) {
                drawCircle(
                    color = ApexColors.Cyan.copy(alpha = 0.28f),
                    radius = carLen * 0.95f,
                    center = Offset(sx, sy)
                )
                drawCircle(
                    color = ApexColors.Cyan,
                    radius = carLen * 0.72f,
                    center = Offset(sx, sy),
                    style = Stroke(width = 2.2f)
                )
            }

            // DRS rear wing glow (skipped only in SEVERE thermal tier)
            if (snap.drsActive[i] && !thermalTier.disableGlow) {
                val tailX = sx - cos(headingRad) * carLen * 0.62f
                val tailY = sy - sin(headingRad) * carLen * 0.62f
                drawCircle(
                    color = ApexColors.NeonGreen.copy(alpha = 0.45f),
                    radius = carWid * 1.15f,
                    center = Offset(tailX, tailY)
                )
            }

            // Car silhouette rotated to heading
            rotate(degrees = headingDeg, pivot = Offset(sx, sy)) {
                // Dark drop outline for contrast
                drawRoundRect(
                    color = Color(0xCC06080C),
                    topLeft = Offset(sx - carLen * 0.56f, sy - carWid * 0.62f),
                    size = Size(carLen * 1.12f, carWid * 1.24f),
                    cornerRadius = CornerRadius(4f, 4f)
                )
                // Main chassis body
                drawRoundRect(
                    color = bodyColor,
                    topLeft = Offset(sx - carLen * 0.5f, sy - carWid * 0.5f),
                    size = Size(carLen, carWid),
                    cornerRadius = CornerRadius(3f, 3f)
                )
                // Brake light pulse
                if (snap.braking[i]) {
                    drawRect(
                        color = ApexColors.Crimson,
                        topLeft = Offset(sx - carLen * 0.54f, sy - carWid * 0.30f),
                        size = Size(3.5f, carWid * 0.60f)
                    )
                }
                // Tyre compound dot near nose
                val comp = compounds.getOrElse(snap.tyreCompound[i]) { TyreCompound.MEDIUM }
                drawCircle(
                    color = ApexColors.tyreColor(comp),
                    radius = carWid * 0.24f,
                    center = Offset(sx + carLen * 0.28f, sy)
                )
            }

            // Crisp driver code pill tag (skip clutter when zoomed very far out unless top 3 or selected)
            if (isSelected || snap.positions[i] <= 3 || baseScale > fitScale * 1.25f) {
                val tag = snap.driverCodes[i]
                val tagY = sy - carLen * 0.80f
                val tw = labelPaint.measureText(tag)
                nCanvas.drawRoundRect(
                    sx - tw * 0.55f - 4f,
                    tagY - 18f,
                    sx + tw * 0.55f + 4f,
                    tagY + 4f,
                    5f, 5f,
                    labelBgPaint
                )
                labelPaint.color = if (isSelected) android.graphics.Color.CYAN else android.graphics.Color.WHITE
                nCanvas.drawText(tag, sx, tagY - 1f, labelPaint)
            }
        }

        // Dynamic rain streak particles (throttled/disabled under THERMAL_STATUS_MODERATE+)
        if (snap.isRaining && !thermalTier.reduceParticles) {
            val dropCount = if (snap.heavyRain) 85 else 38
            val t = (frameNs % 10_000_000_000L) / 1_000_000_000f
            val rainColor = ApexColors.RainBlue.copy(alpha = if (snap.heavyRain) 0.36f else 0.22f)
            for (i in 0 until dropCount) {
                val seed = rainSeeds[i % rainSeeds.size]
                val x = ((seed * 1.73f + t * 0.42f) % 1f) * w
                val y = ((seed * 3.17f + t * (if (snap.heavyRain) 1.35f else 0.92f)) % 1f) * h
                drawLine(rainColor, Offset(x, y), Offset(x - 10f, y + 22f), strokeWidth = 1.6f)
            }
        }
    }
}

private class TrackVectorGeometry(
    val centerPath: Path,
    val pitPath: Path,
    val drsPaths: List<Path>,
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
    val sfX: Float,
    val sfY: Float,
    val sfNx: Float,
    val sfNy: Float
)

private fun buildTrackPaths(lut: TrackSplineLut): TrackVectorGeometry {
    val n = lut.sampleCount
    val stride = 4
    val center = Path()
    for (i in 0 until n step stride) {
        val px = lut.x[i].toFloat()
        val py = lut.y[i].toFloat()
        if (i == 0) center.moveTo(px, py) else center.lineTo(px, py)
    }
    center.close()

    // Pit lane path offset along pitSide normal between pitEntryFrac and pitExitFrac
    val pit = Path()
    val pitOffset = lut.definition.pitSide * (lut.halfWidthMeters + 8.5)
    val startIdx = (lut.definition.pitEntryFrac * n).toInt() % n
    val endIdx = (lut.definition.pitExitFrac * n).toInt() % n
    var idx = startIdx
    var first = true
    var guard = 0
    while (guard < n) {
        val px = (lut.x[idx] + lut.nx[idx] * pitOffset).toFloat()
        val py = (lut.y[idx] + lut.ny[idx] * pitOffset).toFloat()
        if (first) {
            pit.moveTo(px, py)
            first = false
        } else {
            pit.lineTo(px, py)
        }
        if (idx == endIdx) break
        idx = (idx + stride) % n
        guard += stride
    }

    // DRS zone edge highlight paths
    val drsPaths = lut.definition.drsZones.map { z ->
        val p = Path()
        val sIdx = (z.startFrac * n).toInt() % n
        val eIdx = (z.endFrac * n).toInt() % n
        var k = sIdx
        var isFirst = true
        var g = 0
        val edge = -(lut.halfWidthMeters + 2.8) * lut.definition.pitSide
        while (g < n) {
            val px = (lut.x[k] + lut.nx[k] * edge).toFloat()
            val py = (lut.y[k] + lut.ny[k] * edge).toFloat()
            if (isFirst) {
                p.moveTo(px, py)
                isFirst = false
            } else {
                p.lineTo(px, py)
            }
            if (k == eIdx) break
            k = (k + stride) % n
            g += stride
        }
        p
    }

    return TrackVectorGeometry(
        centerPath = center,
        pitPath = pit,
        drsPaths = drsPaths,
        minX = lut.minX.toFloat(),
        maxX = lut.maxX.toFloat(),
        minY = lut.minY.toFloat(),
        maxY = lut.maxY.toFloat(),
        sfX = lut.x[0].toFloat(),
        sfY = lut.y[0].toFloat(),
        sfNx = lut.nx[0].toFloat(),
        sfNy = lut.ny[0].toFloat()
    )
}
