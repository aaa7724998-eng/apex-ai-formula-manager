package com.apexai.formulamanager.ui.race

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.apexai.formulamanager.engine.HudDriverRow
import com.apexai.formulamanager.engine.LiveRaceController
import com.apexai.formulamanager.engine.SimSpeed
import com.apexai.formulamanager.platform.ThermalTier
import com.apexai.formulamanager.ui.theme.ApexColors
import com.apexai.simcore.model.CarStatus
import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.FlagStatus
import com.apexai.simcore.model.PushMode
import com.apexai.simcore.model.TeamOrderType
import com.apexai.simcore.model.TyreCompound
import com.apexai.simcore.track.TrackSplineLut

/**
 * Compact landscape race control screen tailored for POCO X8 Pro Max (~400-430dp height).
 * Only keeps: full-screen 2D canvas + slim top status bar + collapsible left timing tower
 * + compact bottom Principal Command Bar + slide-out Telemetry Drawer.
 * All interactive touch targets >= 44dp, respecting displayCutoutPadding().
 */
@Composable
fun RaceScreen(
    controller: LiveRaceController,
    trackLut: TrackSplineLut,
    allDrivers: List<Driver>,
    thermalTier: ThermalTier,
    onExitToHub: () -> Unit
) {
    val hud by controller.hudState.collectAsState()
    val playerRows = remember(hud.rows) { hud.rows.filter { it.isPlayerTeam }.sortedBy { it.carNumber } }
    var selectedDriverId by remember { mutableStateOf(playerRows.firstOrNull()?.driverId ?: hud.rows.firstOrNull()?.driverId) }
    var activePlayerDriverId by remember { mutableStateOf(playerRows.firstOrNull()?.driverId) }
    var towerExpanded by remember { mutableStateOf(true) }
    var drawerOpen by remember { mutableStateOf(false) }
    var followCamera by remember { mutableStateOf(false) }
    var pitPickerOpen by remember { mutableStateOf(false) }

    val selectedRow = hud.rows.firstOrNull { it.driverId == selectedDriverId } ?: hud.rows.firstOrNull()
    val activePlayerRow = playerRows.firstOrNull { it.driverId == activePlayerDriverId } ?: playerRows.firstOrNull()
    val leaderRow = hud.rows.firstOrNull()
    val driverMap = remember(allDrivers) { allDrivers.associateBy { it.id } }

    Box(modifier = Modifier.fillMaxSize().background(ApexColors.Background)) {
        // 1. Full-screen 120Hz Draw-Phase interpolated 2D circuit canvas
        Track2DCanvas(
            controller = controller,
            trackLut = trackLut,
            selectedDriverId = selectedDriverId,
            followSelected = followCamera,
            thermalTier = thermalTier,
            modifier = Modifier.fillMaxSize()
        )

        // Foreground UI safely padded away from display cutout & gesture edges
        Box(
            modifier = Modifier
                .fillMaxSize()
                .displayCutoutPadding()
                .padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            // 2. Slim Top Telemetry Status Bar
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(ApexColors.SurfaceOverlay, RoundedCornerShape(10.dp))
                    .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChipButton(
                        text = if (towerExpanded) "HIDE" else "POS",
                        selected = towerExpanded,
                        onClick = { towerExpanded = !towerExpanded }
                    )
                    Column {
                        Text(
                            text = hud.trackName,
                            color = ApexColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                        Text(
                            text = "LAP ${hud.currentLap}/${hud.totalLaps}  •  ${hud.weatherCondition.displayName} ${(hud.trackWetness * 100).toInt()}%  •  ${hud.trackTempC.toInt()}°C",
                            color = if (hud.trackWetness > 0.15) ApexColors.RainBlue else ApexColors.TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp
                        )
                    }
                    if (hud.flagStatus != FlagStatus.GREEN) {
                        Box(
                            modifier = Modifier
                                .background(ApexColors.Amber, RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        ) {
                            Text(hud.flagStatus.name, color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Right cluster: speed controls + camera + thermal + telemetry drawer + hub exit
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    for (spd in SimSpeed.entries) {
                        ChipButton(
                            text = spd.label,
                            selected = hud.simSpeed == spd,
                            accent = ApexColors.Amber,
                            onClick = { controller.setSpeed(spd) }
                        )
                    }
                    if (!hud.finished) {
                        ChipButton(
                            text = "SKIP",
                            selected = false,
                            accent = ApexColors.Crimson,
                            onClick = { controller.headlessFinishRace() }
                        )
                    }
                    ChipButton(
                        text = if (followCamera) "CAM:CAR" else "CAM:ALL",
                        selected = followCamera,
                        onClick = { followCamera = !followCamera }
                    )
                    ChipButton(
                        text = "TLM",
                        selected = drawerOpen,
                        accent = ApexColors.Cyan,
                        onClick = { drawerOpen = !drawerOpen }
                    )
                    Box(
                        modifier = Modifier
                            .background(
                                when (thermalTier) {
                                    ThermalTier.NORMAL -> Color(0xFF153127)
                                    ThermalTier.MODERATE -> Color(0xFF3A2C0A)
                                    ThermalTier.SEVERE -> Color(0xFF3D121B)
                                },
                                RoundedCornerShape(6.dp)
                            )
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = thermalTier.label,
                            color = when (thermalTier) {
                                ThermalTier.NORMAL -> ApexColors.NeonGreen
                                ThermalTier.MODERATE -> ApexColors.Amber
                                ThermalTier.SEVERE -> ApexColors.Crimson
                            },
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    ChipButton(
                        text = if (hud.finished) "DONE" else "HUB",
                        selected = hud.finished,
                        accent = ApexColors.NeonGreen,
                        onClick = onExitToHub
                    )
                }
            }

            // 3. Collapsible Left Compact Timing Tower
            AnimatedVisibility(
                visible = towerExpanded,
                enter = slideInHorizontally { -it },
                exit = slideOutHorizontally { -it },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(top = 52.dp, bottom = 58.dp)
            ) {
                LazyColumn(
                    modifier = Modifier
                        .width(156.dp)
                        .fillMaxHeight()
                        .background(ApexColors.SurfaceOverlay, RoundedCornerShape(10.dp))
                        .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                        .padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(hud.rows, key = { it.driverId }) { row ->
                        val isSel = row.driverId == selectedDriverId
                        val gapTxt = when {
                            row.status == CarStatus.DNF -> "OUT"
                            row.inPitLane -> "PIT"
                            row.position == 1 -> "LEAD"
                            else -> "+%.1f".format(row.gapSeconds)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 32.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(
                                    when {
                                        isSel -> Color(0xFF1D3548)
                                        row.isPlayerTeam -> Color(0xFF132534)
                                        else -> Color.Transparent
                                    }
                                )
                                .clickable {
                                    selectedDriverId = row.driverId
                                    if (row.isPlayerTeam) activePlayerDriverId = row.driverId
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "%2d".format(row.position),
                                color = if (row.isPlayerTeam) ApexColors.Cyan else ApexColors.TextSecondary,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                modifier = Modifier.width(18.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(18.dp)
                                    .background(ApexColors.parseHex(row.teamColorHex))
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = row.driverCode,
                                color = if (row.status == CarStatus.DNF) ApexColors.TextMuted else ApexColors.TextPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                modifier = Modifier.width(30.dp)
                            )
                            // Tyre compound + mini life bar
                            Box(
                                modifier = Modifier
                                    .background(ApexColors.tyreColor(row.compound).copy(alpha = 0.22f), RoundedCornerShape(3.dp))
                                    .padding(horizontal = 3.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = row.compound.shortCode,
                                    color = ApexColors.tyreColor(row.compound),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = "${((1f - row.tyreWear) * 100).toInt()}%",
                                color = if (row.tyreWear > row.compound.cliffThreshold) ApexColors.Crimson else ApexColors.TextMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 8.sp,
                                modifier = Modifier.width(24.dp)
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = if (row.penaltiesSeconds > 0) "$gapTxt*" else gapTxt,
                                color = if (row.inPitLane) ApexColors.Amber else if (row.drsActive) ApexColors.NeonGreen else ApexColors.TextSecondary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp
                            )
                        }
                    }
                }
            }

            // 4. Smart Auto-Advisor Floating Banner (above bottom command bar)
            val advisor = activePlayerRow?.let { hud.advisorByPlayerDriver[it.driverId] }
            if (advisor != null && !hud.finished) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(bottom = 54.dp, start = if (towerExpanded) 164.dp else 4.dp)
                        .background(
                            if (advisor.urgency >= 3) Color(0xE63D161E) else Color(0xE6152738),
                            RoundedCornerShape(8.dp)
                        )
                        .border(1.dp, if (advisor.urgency >= 3) ApexColors.Crimson else ApexColors.Cyan, RoundedCornerShape(8.dp))
                        .clickable { controller.adoptAdvisor(activePlayerRow.driverId, advisor) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${activePlayerRow.driverCode} ADV: ${advisor.title}",
                        color = if (advisor.urgency >= 3) ApexColors.Amber else ApexColors.Cyan,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp
                    )
                    Text(
                        text = "TAP TO APPLY",
                        color = ApexColors.NeonGreen,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Optional compound picker popup above bottom bar
            if (pitPickerOpen && activePlayerRow != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 56.dp)
                        .background(ApexColors.SurfaceOverlay, RoundedCornerShape(10.dp))
                        .border(1.dp, ApexColors.Amber, RoundedCornerShape(10.dp))
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (comp in TyreCompound.entries) {
                        ChipButton(
                            text = "PIT ${comp.shortCode}",
                            selected = false,
                            accent = ApexColors.tyreColor(comp),
                            onClick = {
                                controller.requestPitStop(activePlayerRow.driverId, comp)
                                pitPickerOpen = false
                            }
                        )
                    }
                    ChipButton(
                        text = "X",
                        selected = false,
                        accent = ApexColors.TextMuted,
                        onClick = { pitPickerOpen = false }
                    )
                }
            }

            // 5. Compact Bottom Principal Command Bar (all targets >= 44dp)
            if (activePlayerRow != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(ApexColors.SurfaceOverlay, RoundedCornerShape(10.dp))
                        .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    // Driver 1 / 2 switcher
                    for (pr in playerRows) {
                        ChipButton(
                            text = "P${pr.position} ${pr.driverCode}",
                            selected = pr.driverId == activePlayerRow.driverId,
                            accent = ApexColors.Cyan,
                            onClick = {
                                activePlayerDriverId = pr.driverId
                                selectedDriverId = pr.driverId
                            }
                        )
                    }
                    Box(Modifier.width(1.dp).height(26.dp).background(ApexColors.Border))
                    // High-leverage Principal Commands
                    ChipButton(
                        text = "OVERDRIVE",
                        selected = activePlayerRow.pushMode == PushMode.OVERDRIVE,
                        accent = ApexColors.Crimson,
                        onClick = {
                            val next = if (activePlayerRow.pushMode == PushMode.OVERDRIVE) PushMode.STANDARD else PushMode.OVERDRIVE
                            controller.setPushMode(activePlayerRow.driverId, next)
                        }
                    )
                    ChipButton(
                        text = "TYRE SAVE",
                        selected = activePlayerRow.pushMode == PushMode.SUPER_SAVE,
                        accent = ApexColors.NeonGreen,
                        onClick = {
                            val next = if (activePlayerRow.pushMode == PushMode.SUPER_SAVE) PushMode.STANDARD else PushMode.SUPER_SAVE
                            controller.setPushMode(activePlayerRow.driverId, next)
                        }
                    )
                    ChipButton(
                        text = if (activePlayerRow.pitRequested) "BOXING" else "UNDERCUT",
                        selected = activePlayerRow.pitRequested,
                        accent = ApexColors.Amber,
                        onClick = { pitPickerOpen = !pitPickerOpen }
                    )
                    ChipButton(
                        text = "TOW",
                        selected = activePlayerRow.teamOrder == TeamOrderType.SLIPSTREAM_TOW,
                        accent = ApexColors.Cyan,
                        onClick = {
                            val next = if (activePlayerRow.teamOrder == TeamOrderType.SLIPSTREAM_TOW) TeamOrderType.NONE else TeamOrderType.SLIPSTREAM_TOW
                            controller.setTeamOrder(activePlayerRow.driverId, next)
                        }
                    )
                    ChipButton(
                        text = "HOLD",
                        selected = activePlayerRow.teamOrder == TeamOrderType.HOLD_UP_RIVALS,
                        accent = ApexColors.Amber,
                        onClick = {
                            val next = if (activePlayerRow.teamOrder == TeamOrderType.HOLD_UP_RIVALS) TeamOrderType.NONE else TeamOrderType.HOLD_UP_RIVALS
                            controller.setTeamOrder(activePlayerRow.driverId, next)
                        }
                    )
                    ChipButton(
                        text = "SWAP",
                        selected = activePlayerRow.teamOrder == TeamOrderType.SWAP_POSITIONS,
                        accent = ApexColors.Purple,
                        onClick = {
                            val next = if (activePlayerRow.teamOrder == TeamOrderType.SWAP_POSITIONS) TeamOrderType.NONE else TeamOrderType.SWAP_POSITIONS
                            controller.setTeamOrder(activePlayerRow.driverId, next)
                        }
                    )
                    ChipButton(
                        text = if (activePlayerRow.autoStrategyEnabled) "AUTO:ON" else "AUTO:OFF",
                        selected = activePlayerRow.autoStrategyEnabled,
                        accent = ApexColors.NeonGreen,
                        onClick = { controller.setAutoStrategy(activePlayerRow.driverId, !activePlayerRow.autoStrategyEnabled) }
                    )
                }
            }

            // 6. Right-side slide-out Telemetry Drawer
            AnimatedVisibility(
                visible = drawerOpen && selectedRow != null,
                enter = slideInHorizontally { it },
                exit = slideOutHorizontally { it },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(top = 52.dp, bottom = 58.dp)
            ) {
                selectedRow?.let { row ->
                    TelemetryDrawer(
                        selectedRow = row,
                        leaderRow = leaderRow,
                        driverModel = driverMap[row.driverId],
                        onClose = { drawerOpen = false }
                    )
                }
            }

            // Race Finished Overlay Summary Chip
            if (hud.finished) {
                val winner = hud.rows.firstOrNull()
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .background(ApexColors.SurfaceOverlay, RoundedCornerShape(14.dp))
                        .border(2.dp, ApexColors.NeonGreen, RoundedCornerShape(14.dp))
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column {
                        Text("CHECKERED FLAG", color = ApexColors.NeonGreen, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        Text(
                            text = "P1 ${winner?.driverName ?: ""} (${winner?.teamShort ?: ""})",
                            color = ApexColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                        if (hud.fastestLapCode != null) {
                            Text(
                                text = "Fastest Lap: ${hud.fastestLapCode} (${"%.2f".format(hud.fastestLapSeconds)}s)",
                                color = ApexColors.Purple,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            )
                        }
                    }
                    ChipButton(
                        text = "CONTINUE",
                        selected = true,
                        accent = ApexColors.NeonGreen,
                        onClick = onExitToHub
                    )
                }
            }
        }
    }
}

@Composable
private fun ChipButton(
    text: String,
    selected: Boolean,
    accent: Color = ApexColors.Cyan,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) accent.copy(alpha = 0.24f) else ApexColors.SurfaceElevated)
            .border(1.dp, if (selected) accent else ApexColors.Border, RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (selected) accent else ApexColors.TextPrimary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1
        )
    }
}
