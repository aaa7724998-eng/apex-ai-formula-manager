package com.apexai.formulamanager.ui.hub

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.apexai.formulamanager.platform.ThermalTier
import com.apexai.formulamanager.ui.theme.ApexColors
import com.apexai.simcore.ai.StrategyGenomePhysics
import com.apexai.simcore.career.CareerState
import com.apexai.simcore.career.RdEngine
import com.apexai.simcore.career.RdRiskLevel
import com.apexai.simcore.career.RdSubsystem
import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.NamingOverridePack
import com.apexai.simcore.model.StrategyGenome
import com.apexai.simcore.model.TrainingFocus
import com.apexai.simcore.track.TrackDefinition
import com.apexai.simcore.track.TrackRepository

enum class HubTab(val label: String) {
    CALENDAR("CALENDAR"),
    DRIVERS("DRIVERS"),
    RD("R&D LAB"),
    STANDINGS("STANDINGS"),
    SETTINGS("SETTINGS")
}

@Composable
fun TeamHubScreen(
    career: CareerState,
    activeNamingPack: NamingOverridePack?,
    thermalTier: ThermalTier,
    statusMessage: String?,
    isBusy: Boolean,
    onRunQualifying: () -> Unit,
    onStartLiveRace: () -> Unit,
    onSimWeekend: () -> Unit,
    onSimSeason: () -> Unit,
    onAdvanceSeason: () -> Unit,
    onSetTrainingFocus: (String, TrainingFocus) -> Unit,
    onSignDriver: (String, String) -> Unit,
    onRunRd: (RdSubsystem, RdRiskLevel) -> Unit,
    onRedesignConcept: () -> Unit,
    onReplaceComponent: (String) -> Unit,
    onUpdatePrincipalMultiplier: (Float) -> Unit,
    onUpdateDefaultLaps: (Int) -> Unit,
    onExportSaveJson: () -> Unit,
    onImportSaveJson: () -> Unit,
    onApplyBundledRealStylePack: () -> Unit,
    onResetDefaultNames: () -> Unit,
    onImportNamingPackJson: () -> Unit,
    onExportNamingPackJson: () -> Unit,
    onNewCareer: () -> Unit
) {
    var activeTab by remember { mutableStateOf(HubTab.CALENDAR) }
    val playerTeam = career.playerTeam()
    val tracksById = remember(activeNamingPack) {
        TrackRepository.loadTracks(activeNamingPack).associateBy { it.id }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ApexColors.Background)
            .displayCutoutPadding()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Slim Header & Navigation Tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column {
                    Text(
                        text = playerTeam.name,
                        color = ApexColors.Cyan,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "S${career.season} • R${(career.currentRoundIndex + 1).coerceAtMost(career.calendarTrackIds.size)}/${career.calendarTrackIds.size} • CAP \$${"%.1f".format(RdEngine.COST_CAP_MILLIONS - playerTeam.costCapSpentMillions)}M • ATR ${"%.2f".format(playerTeam.atrEfficiency)}x",
                        color = ApexColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                for (tab in HubTab.entries) {
                    HubButton(
                        text = tab.label,
                        selected = activeTab == tab,
                        accent = ApexColors.Cyan,
                        onClick = { activeTab = tab }
                    )
                }
            }
        }

        if (statusMessage != null) {
            Text(
                text = statusMessage,
                color = ApexColors.Amber,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF261E0A), RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }

        // Main Content Area
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                HubTab.CALENDAR -> CalendarTab(
                    career = career,
                    tracksById = tracksById,
                    isBusy = isBusy,
                    onRunQualifying = onRunQualifying,
                    onStartLiveRace = onStartLiveRace,
                    onSimWeekend = onSimWeekend,
                    onSimSeason = onSimSeason,
                    onAdvanceSeason = onAdvanceSeason
                )
                HubTab.DRIVERS -> DriversTab(
                    career = career,
                    onSetTrainingFocus = onSetTrainingFocus,
                    onSignDriver = onSignDriver
                )
                HubTab.RD -> RdTab(
                    career = career,
                    onRunRd = onRunRd,
                    onRedesignConcept = onRedesignConcept,
                    onReplaceComponent = onReplaceComponent
                )
                HubTab.STANDINGS -> StandingsTab(career = career)
                HubTab.SETTINGS -> SettingsTab(
                    career = career,
                    activeNamingPack = activeNamingPack,
                    thermalTier = thermalTier,
                    onUpdatePrincipalMultiplier = onUpdatePrincipalMultiplier,
                    onUpdateDefaultLaps = onUpdateDefaultLaps,
                    onExportSaveJson = onExportSaveJson,
                    onImportSaveJson = onImportSaveJson,
                    onApplyBundledRealStylePack = onApplyBundledRealStylePack,
                    onResetDefaultNames = onResetDefaultNames,
                    onImportNamingPackJson = onImportNamingPackJson,
                    onExportNamingPackJson = onExportNamingPackJson,
                    onNewCareer = onNewCareer
                )
            }
        }
    }
}

@Composable
private fun CalendarTab(
    career: CareerState,
    tracksById: Map<String, TrackDefinition>,
    isBusy: Boolean,
    onRunQualifying: () -> Unit,
    onStartLiveRace: () -> Unit,
    onSimWeekend: () -> Unit,
    onSimSeason: () -> Unit,
    onAdvanceSeason: () -> Unit
) {
    val currentTrack = tracksById[career.currentTrackId()]
    val seasonDone = career.isSeasonComplete()
    val playerDrvs = career.activeDriversForTeam(career.playerTeamId)
    val playerTeam = career.playerTeam()

    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Left Pane: Next Grand Prix & Actions
        Column(
            modifier = Modifier
                .weight(1.1f)
                .fillMaxHeight()
                .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                .padding(12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (seasonDone) {
                Text("SEASON ${career.season} COMPLETE", color = ApexColors.NeonGreen, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                val wdc = career.driverStandings().first()
                val wcc = career.constructorStandings().first()
                Text("WDC Leader: ${wdc.name} (${wdc.seasonPoints} pts)", color = ApexColors.TextPrimary, fontSize = 12.sp)
                Text("WCC Leader: ${wcc.name} (${wcc.seasonPoints} pts)", color = ApexColors.Amber, fontSize = 12.sp)
                if (career.season >= career.nextRegulationResetSeason) {
                    Text(
                        "MAJOR REGULATION RESET INCOMING NEXT SEASON!",
                        color = ApexColors.Crimson,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                }
                HubButton(
                    text = if (isBusy) "ADVANCING..." else "ADVANCE TO SEASON ${career.season + 1}",
                    selected = true,
                    accent = ApexColors.NeonGreen,
                    onClick = { if (!isBusy) onAdvanceSeason() }
                )
            } else if (currentTrack != null) {
                Text(
                    text = "NEXT ROUND  •  R${career.currentRoundIndex + 1}/${career.calendarTrackIds.size}",
                    color = ApexColors.Cyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${currentTrack.name} (${currentTrack.country})",
                    color = ApexColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${currentTrack.style.label}  •  Pit Loss ${"%.1f".format(currentTrack.pitLossSeconds)}s  •  Abrasion ${"%.2f".format(currentTrack.asphaltRoughness)}x  •  Rain ${(currentTrack.rainProbability * 100).toInt()}%  •  ${career.defaultRaceLaps} Laps",
                    color = ApexColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
                Text(
                    text = "Car Rating ${"%.1f".format(playerTeam.specs.overallRating())}  •  Rivalry ${(playerTeam.rivalryLevel * 100).toInt()}%  •  Next Reg Reset: S${career.nextRegulationResetSeason}",
                    color = ApexColors.Amber,
                    fontSize = 10.sp
                )

                // Qualifying summary if completed
                val q = career.lastQualifying?.takeIf { it.trackId == currentTrack.id }
                if (q != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ApexColors.SurfaceElevated, RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    ) {
                        Text("QUALIFYING (${q.weather.displayName})", color = ApexColors.NeonGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        val p1 = q.entries.first()
                        Text("Pole: P1 ${p1.driverCode} (${"%.2f".format(p1.bestLapSeconds)}s)", color = ApexColors.TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                        playerDrvs.forEach { d ->
                            val e = q.entries.firstOrNull { it.driverId == d.id }
                            if (e != null) {
                                Text("Your Driver ${d.code}: P${e.gridPosition} (${e.knockedOutIn} • ${"%.2f".format(e.bestLapSeconds)}s)", color = ApexColors.Cyan, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                            }
                        }
                    }
                }

                // Action Buttons (>=44dp touch height)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    HubButton(
                        text = "Q1/Q2/Q3",
                        selected = q == null,
                        accent = ApexColors.Amber,
                        onClick = { if (!isBusy) onRunQualifying() },
                        modifier = Modifier.weight(1f)
                    )
                    HubButton(
                        text = "LIVE RACE",
                        selected = true,
                        accent = ApexColors.NeonGreen,
                        onClick = { if (!isBusy) onStartLiveRace() },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    HubButton(
                        text = if (isBusy) "SIMMING..." else "QUICK-SIM WKND",
                        selected = false,
                        accent = ApexColors.Cyan,
                        onClick = { if (!isBusy) onSimWeekend() },
                        modifier = Modifier.weight(1f)
                    )
                    HubButton(
                        text = if (isBusy) "SIMMING..." else "HEADLESS SEASON",
                        selected = false,
                        accent = ApexColors.Purple,
                        onClick = { if (!isBusy) onSimSeason() },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Right Pane: 20-Track Season Calendar
        LazyColumn(
            modifier = Modifier
                .weight(0.9f)
                .fillMaxHeight()
                .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            items(career.calendarTrackIds.indices.toList()) { idx ->
                val trk = tracksById[career.calendarTrackIds[idx]]
                val done = idx < career.currentRoundIndex
                val isCur = idx == career.currentRoundIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isCur) Color(0xFF173144) else Color.Transparent, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "R%02d".format(idx + 1),
                        color = if (isCur) ApexColors.Cyan else if (done) ApexColors.TextMuted else ApexColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        modifier = Modifier.width(30.dp)
                    )
                    Text(
                        text = trk?.name ?: career.calendarTrackIds[idx],
                        color = if (done) ApexColors.TextMuted else ApexColors.TextPrimary,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = trk?.country?.take(3)?.uppercase() ?: "",
                        color = ApexColors.TextSecondary,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (done) "DONE" else if (isCur) "NEXT" else "${((trk?.rainProbability ?: 0.0) * 100).toInt()}%☂",
                        color = if (done) ApexColors.NeonGreen else if (isCur) ApexColors.Amber else ApexColors.RainBlue,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun DriversTab(
    career: CareerState,
    onSetTrainingFocus: (String, TrainingFocus) -> Unit,
    onSignDriver: (String, String) -> Unit
) {
    val playerDrvs = career.activeDriversForTeam(career.playerTeamId)
    var selectedReplaceId by remember(playerDrvs) { mutableStateOf(playerDrvs.lastOrNull()?.id ?: "") }

    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Left: Active Player Team Drivers + Training Focus + 8D Genome
        Column(
            modifier = Modifier
                .weight(1.15f)
                .fillMaxHeight()
                .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                .padding(10.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("YOUR LINEUP & AI EVOLUTION", color = ApexColors.Cyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            for (d in playerDrvs) {
                val isTarget = d.id == selectedReplaceId
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ApexColors.SurfaceElevated, RoundedCornerShape(8.dp))
                        .border(1.dp, if (isTarget) ApexColors.Amber else ApexColors.Border, RoundedCornerShape(8.dp))
                        .clickable { selectedReplaceId = d.id }
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("${d.code}  ${d.name}  (${d.age}y)", color = ApexColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Text("OVR ${"%.1f".format(d.dna.overall())} • ${StrategyGenomePhysics.classifyArchetype(d)}", color = ApexColors.Cyan, fontSize = 9.sp)
                    }
                    Text(
                        text = "PACE ${d.dna.pace.toInt()}  SMTH ${d.dna.smoothness.toInt()}  OVT ${d.dna.overtaking.toInt()}  DEF ${d.dna.defending.toInt()}  CON ${d.dna.consistency.toInt()}  WET ${d.dna.wet.toInt()}  FDB ${d.dna.feedback.toInt()}",
                        color = ApexColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    )
                    Text(
                        text = "Ego ${d.personality.ego.toInt()}  Obed ${d.personality.obedience.toInt()}  Aggr ${d.personality.aggression.toInt()}  Risk ${d.personality.risk.toInt()}",
                        color = ApexColors.Amber,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        for (focus in TrainingFocus.entries) {
                            HubButton(
                                text = focus.label,
                                selected = d.trainingFocus == focus,
                                accent = ApexColors.NeonGreen,
                                onClick = { onSetTrainingFocus(d.id, focus) }
                            )
                        }
                    }
                    val gArr = d.genome.toFloatArray()
                    Text(
                        text = "8D: " + gArr.mapIndexed { idx, v -> "${StrategyGenome.DIMENSION_NAMES[idx].take(3)}:${"%.2f".format(v)}" }.joinToString(" "),
                        color = ApexColors.TextMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 8.sp
                    )
                }
            }
        }

        // Right: Youth Academy & Free Agents (1-tap promote replacing highlighted driver)
        LazyColumn(
            modifier = Modifier
                .weight(0.85f)
                .fillMaxHeight()
                .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text("ACADEMY & FREE AGENTS (TAP TO SIGN)", color = ApexColors.Amber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
            items(career.youthAcademy + career.freeAgents, key = { it.id }) { cand ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .background(ApexColors.SurfaceElevated, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${if (cand.isYouthProspect) "[JR]" else "[FA]"} ${cand.name} (${cand.age}y)",
                            color = ApexColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "OVR ${"%.1f".format(cand.dna.overall())} • Pace ${cand.dna.pace.toInt()} • Wet ${cand.dna.wet.toInt()} • \$${"%.1f".format(cand.salaryMillions)}M",
                            color = ApexColors.TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp
                        )
                    }
                    HubButton(
                        text = "SIGN",
                        selected = false,
                        accent = ApexColors.Cyan,
                        onClick = { if (selectedReplaceId.isNotEmpty()) onSignDriver(cand.id, selectedReplaceId) }
                    )
                }
            }
        }
    }
}

@Composable
private fun RdTab(
    career: CareerState,
    onRunRd: (RdSubsystem, RdRiskLevel) -> Unit,
    onRedesignConcept: () -> Unit,
    onReplaceComponent: (String) -> Unit
) {
    val team = career.playerTeam()
    val w = team.componentWear
    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Left: Subsystems & Upgrades
        Column(
            modifier = Modifier
                .weight(1.2f)
                .fillMaxHeight()
                .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                .padding(10.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "CAR R&D  •  CEILING ${"%.1f".format(team.conceptCeiling)}  •  WIND TUNNEL ${(team.windTunnelCalibration * 100).toInt()}%  •  ATR ${"%.2f".format(team.atrEfficiency)}x",
                color = ApexColors.Cyan,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
            val subs = listOf(
                Triple(RdSubsystem.POWER_UNIT, team.specs.powerUnitRating(), "HP ${team.specs.horsepower.toInt()} / ERS ${team.specs.ersEfficiency.toInt()} / REL ${team.specs.reliability.toInt()}"),
                Triple(RdSubsystem.AERO, team.specs.aeroRating(), "LS ${team.specs.lowSpeedDownforce.toInt()} / HS ${team.specs.highSpeedDownforce.toInt()} / DRG ${team.specs.dragEfficiency.toInt()}"),
                Triple(RdSubsystem.CHASSIS, team.specs.chassisRating(), "GRP ${team.specs.mechanicalGrip.toInt()} / TYR ${team.specs.tyrePreservation.toInt()} / WGT ${team.specs.weightOptimization.toInt()}")
            )
            for ((sub, rating, detail) in subs) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ApexColors.SurfaceElevated, RoundedCornerShape(8.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${sub.label}  (${"%.1f".format(rating)})", color = ApexColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        Text(detail, color = ApexColors.TextSecondary, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (risk in RdRiskLevel.entries) {
                            HubButton(
                                text = "${risk.label} \$${risk.costMillions.toInt()}M",
                                selected = false,
                                accent = when (risk) {
                                    RdRiskLevel.CONSERVATIVE -> ApexColors.NeonGreen
                                    RdRiskLevel.BALANCED -> ApexColors.Amber
                                    RdRiskLevel.AGGRESSIVE -> ApexColors.Crimson
                                },
                                onClick = { onRunRd(sub, risk) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
            HubButton(
                text = "CONCEPT REDESIGN (\$18M — RAISE CEILING)",
                selected = false,
                accent = ApexColors.Purple,
                onClick = onRedesignConcept,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Right: Component Wear & R&D Log
        Column(
            modifier = Modifier
                .weight(0.8f)
                .fillMaxHeight()
                .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("COMPONENTS (GRID PEN: +${w.pendingGridPenalty})", color = ApexColors.Amber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            ComponentRow("Power Unit (#${w.puUsedCount}/${RdEngine.FREE_PU_ALLOCATION})", w.powerUnitWear.toFloat()) { onReplaceComponent("PU") }
            ComponentRow("Gearbox (#${w.gearboxUsedCount}/${RdEngine.FREE_GEARBOX_ALLOCATION})", w.gearboxWear.toFloat()) { onReplaceComponent("GBX") }
            ComponentRow("Battery (#${w.batteryUsedCount}/${RdEngine.FREE_BATTERY_ALLOCATION})", w.batteryWear.toFloat()) { onReplaceComponent("BAT") }

            Spacer(Modifier.height(4.dp))
            Text("RECENT R&D LOG", color = ApexColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items(career.recentRdLog) { line ->
                    Text(
                        text = line,
                        color = if (line.contains("ERROR") || line.contains("RESET")) ApexColors.Crimson else ApexColors.TextSecondary,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun ComponentRow(label: String, wear: Float, onReplace: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = ApexColors.TextPrimary, fontSize = 10.sp)
            LinearProgressIndicator(
                progress = { (1f - wear).coerceIn(0f, 1f) },
                color = if (wear > 0.72f) ApexColors.Crimson else ApexColors.NeonGreen,
                trackColor = ApexColors.Background,
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))
            )
        }
        HubButton(text = "NEW", selected = false, accent = ApexColors.Amber, onClick = onReplace)
    }
}

@Composable
private fun StandingsTab(career: CareerState) {
    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // WDC Standings
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            item { Text("DRIVER CHAMPIONSHIP (WDC)", color = ApexColors.Cyan, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
            val standings = career.driverStandings()
            items(standings.indices.toList()) { idx ->
                val d = standings[idx]
                val team = career.teams.firstOrNull { it.id == d.teamId }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (team?.isPlayerTeam == true) Color(0xFF142736) else Color.Transparent, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("%2d".format(idx + 1), color = ApexColors.TextSecondary, fontFamily = FontFamily.Monospace, fontSize = 10.sp, modifier = Modifier.width(20.dp))
                    Text(d.code, color = ApexColors.parseHex(team?.primaryColorHex ?: "#00E5FF"), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, fontSize = 10.sp, modifier = Modifier.width(34.dp))
                    Text(d.name, color = ApexColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.weight(1f))
                    Text("${d.seasonPoints} pts", color = ApexColors.Amber, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                }
            }
        }

        // WCC + Hall of Fame
        Column(modifier = Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LazyColumn(
                modifier = Modifier
                    .weight(1.1f)
                    .fillMaxWidth()
                    .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                    .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                item { Text("CONSTRUCTORS (WCC)", color = ApexColors.Amber, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                val teams = career.constructorStandings()
                items(teams.indices.toList()) { idx ->
                    val t = teams[idx]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (t.isPlayerTeam) Color(0xFF142736) else Color.Transparent, RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("%2d".format(idx + 1), color = ApexColors.TextSecondary, fontFamily = FontFamily.Monospace, fontSize = 10.sp, modifier = Modifier.width(20.dp))
                        Text(t.name, color = ApexColors.parseHex(t.primaryColorHex), fontWeight = FontWeight.Bold, fontSize = 10.sp, modifier = Modifier.weight(1f))
                        Text("R${"%.0f".format(t.specs.overallRating())}", color = ApexColors.TextMuted, fontFamily = FontFamily.Monospace, fontSize = 9.sp, modifier = Modifier.width(34.dp))
                        Text("${t.seasonPoints} pts", color = ApexColors.TextPrimary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    }
                }
            }
            LazyColumn(
                modifier = Modifier
                    .weight(0.9f)
                    .fillMaxWidth()
                    .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                    .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                item { Text("HALL OF FAME & PAST CHAMPIONS", color = ApexColors.Purple, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                items(career.championHistory.reversed()) { ch ->
                    Text(
                        "S${ch.season}: ${ch.wdcDriverName} / ${ch.wccTeamName}${if (ch.regulationResetOccurred) " [REG]" else ""}",
                        color = ApexColors.TextPrimary,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                items(career.hallOfFame.take(10)) { h ->
                    Text(
                        "★ ${h.name} (Ret S${h.retiredSeason}): ${h.careerTitles}T ${h.careerWins}W ${h.careerPoints}pts",
                        color = ApexColors.Amber,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    career: CareerState,
    activeNamingPack: NamingOverridePack?,
    thermalTier: ThermalTier,
    onUpdatePrincipalMultiplier: (Float) -> Unit,
    onUpdateDefaultLaps: (Int) -> Unit,
    onExportSaveJson: () -> Unit,
    onImportSaveJson: () -> Unit,
    onApplyBundledRealStylePack: () -> Unit,
    onResetDefaultNames: () -> Unit,
    onImportNamingPackJson: () -> Unit,
    onExportNamingPackJson: () -> Unit,
    onNewCareer: () -> Unit
) {
    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Left: Gameplay Sliders
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                .padding(12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("GAMEPLAY & HARDWARE", color = ApexColors.Cyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text(
                "Principal Impact Multiplier: ${"%.1f".format(career.principalImpactMultiplier)}x (training, R&D & orders)",
                color = ApexColors.TextPrimary,
                fontSize = 11.sp
            )
            Slider(
                value = career.principalImpactMultiplier,
                onValueChange = onUpdatePrincipalMultiplier,
                valueRange = 1.0f..2.5f,
                steps = 14,
                colors = SliderDefaults.colors(thumbColor = ApexColors.Cyan, activeTrackColor = ApexColors.Cyan)
            )
            Text(
                "Race Distance: ${career.defaultRaceLaps} laps (12–20)",
                color = ApexColors.TextPrimary,
                fontSize = 11.sp
            )
            Slider(
                value = career.defaultRaceLaps.toFloat(),
                onValueChange = { onUpdateDefaultLaps(it.toInt().coerceIn(12, 20)) },
                valueRange = 12f..20f,
                steps = 7,
                colors = SliderDefaults.colors(thumbColor = ApexColors.Amber, activeTrackColor = ApexColors.Amber)
            )
            Text(
                "Device Thermal Status: ${thermalTier.label}  •  Particles: ${if (thermalTier.reduceParticles) "REDUCED" else "FULL"}  •  Target: 120Hz",
                color = ApexColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp
            )
            HubButton(
                text = "START NEW CAREER (RESET)",
                selected = false,
                accent = ApexColors.Crimson,
                onClick = onNewCareer
            )
        }

        // Right: Save SAF Export/Import & Naming Pack Override Manager (Option B)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(ApexColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, ApexColors.Border, RoundedCornerShape(10.dp))
                .padding(12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("SAVE BACKUP (SAF JSON)", color = ApexColors.NeonGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                HubButton(text = "EXPORT SAVE JSON", selected = false, accent = ApexColors.NeonGreen, onClick = onExportSaveJson, modifier = Modifier.weight(1f))
                HubButton(text = "IMPORT SAVE JSON", selected = false, accent = ApexColors.Cyan, onClick = onImportSaveJson, modifier = Modifier.weight(1f))
            }
            Text("Tip: Export your save JSON before upgrading ephemeral-signed APK builds.", color = ApexColors.Amber, fontSize = 9.sp)

            Spacer(Modifier.height(4.dp))
            Text(
                "NAMING PACKS (ACTIVE: ${activeNamingPack?.displayName ?: "Original Default"})",
                color = ApexColors.Purple,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                HubButton(text = "APPLY REAL-STYLE", selected = activeNamingPack?.packId == "real_style_v1", accent = ApexColors.Purple, onClick = onApplyBundledRealStylePack, modifier = Modifier.weight(1f))
                HubButton(text = "DEFAULT NAMES", selected = activeNamingPack == null, accent = ApexColors.TextSecondary, onClick = onResetDefaultNames, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                HubButton(text = "IMPORT PACK JSON", selected = false, accent = ApexColors.Cyan, onClick = onImportNamingPackJson, modifier = Modifier.weight(1f))
                HubButton(text = "EXPORT TEMPLATE", selected = false, accent = ApexColors.Amber, onClick = onExportNamingPackJson, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun HubButton(
    text: String,
    selected: Boolean,
    accent: Color = ApexColors.Cyan,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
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
