package com.apexai.formulamanager

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.apexai.formulamanager.platform.ThermalMonitor
import com.apexai.formulamanager.ui.hub.TeamHubScreen
import com.apexai.formulamanager.ui.race.RaceScreen
import com.apexai.formulamanager.ui.theme.ApexTheme
import com.apexai.formulamanager.viewmodel.AppScreen
import com.apexai.formulamanager.viewmodel.GameViewModel

/**
 * Android 16 / POCO X8 Pro Max entry Activity:
 * - enableEdgeToEdge() + LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS (no deprecated SHORT_EDGES)
 * - Transient swipe immersive system bars
 * - Active 120Hz display refresh rate request
 * - PowerManager thermal monitoring with proper onStop/onDestroy cleanup
 * - SAF CreateDocument/OpenDocument launchers for Save JSON & Naming Pack JSON
 */
class MainActivity : ComponentActivity() {
    private val vm: GameViewModel by viewModels()
    private lateinit var thermalMonitor: ThermalMonitor

    private val exportSaveLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) vm.exportSaveToUri(uri)
    }

    private val importSaveLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importSaveFromUri(uri)
    }

    private val importNamingPackLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importNamingPackFromUri(uri)
    }

    private val exportNamingPackLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) vm.exportNamingPackTemplateToUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Android 16 cutout & immersive configuration (strictly ALWAYS, never SHORT_EDGES)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            preferredRefreshRate = 120f
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        request120HzDisplayMode()
        hideSystemBars()

        thermalMonitor = ThermalMonitor(applicationContext)

        setContent {
            ApexTheme {
                val career by vm.career.collectAsState()
                val activePack by vm.activeNamingPack.collectAsState()
                val screen by vm.screen.collectAsState()
                val thermalTier by thermalMonitor.tier.collectAsState()
                val statusMsg by vm.statusMessage.collectAsState()
                val isBusy by vm.isBusy.collectAsState()

                when (val s = screen) {
                    is AppScreen.Hub -> TeamHubScreen(
                        career = career,
                        activeNamingPack = activePack,
                        thermalTier = thermalTier,
                        statusMessage = statusMsg,
                        isBusy = isBusy,
                        onRunQualifying = { vm.runQualifying() },
                        onStartLiveRace = { vm.startLiveRace() },
                        onSimWeekend = { vm.simWeekendHeadless() },
                        onSimSeason = { vm.simSeasonHeadless() },
                        onAdvanceSeason = { vm.advanceToNextSeason() },
                        onSetTrainingFocus = { id, focus -> vm.setDriverTrainingFocus(id, focus) },
                        onSignDriver = { incoming, replace -> vm.signDriver(incoming, replace) },
                        onRunRd = { sub, risk -> vm.runRdProject(sub, risk) },
                        onRedesignConcept = { vm.redesignConcept() },
                        onReplaceComponent = { comp -> vm.replaceComponent(comp) },
                        onUpdatePrincipalMultiplier = { vm.updatePrincipalMultiplier(it) },
                        onUpdateDefaultLaps = { vm.updateDefaultRaceLaps(it) },
                        onExportSaveJson = { exportSaveLauncher.launch("apex_ai_f1_save_s${career.season}.json") },
                        onImportSaveJson = { importSaveLauncher.launch(arrayOf("application/json", "text/*")) },
                        onApplyBundledRealStylePack = { vm.applyBundledRealStylePack() },
                        onResetDefaultNames = { vm.resetDefaultNames() },
                        onImportNamingPackJson = { importNamingPackLauncher.launch(arrayOf("application/json", "text/*")) },
                        onExportNamingPackJson = { exportNamingPackLauncher.launch("real_style_override_template.json") },
                        onNewCareer = { vm.startNewCareer() }
                    )
                    is AppScreen.LiveRace -> RaceScreen(
                        controller = s.controller,
                        trackLut = s.trackLut,
                        allDrivers = career.drivers,
                        thermalTier = thermalTier,
                        onExitToHub = { vm.exitLiveRaceToHub() }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        thermalMonitor.start()
        hideSystemBars()
    }

    override fun onStop() {
        thermalMonitor.stop()
        super.onStop()
    }

    override fun onDestroy() {
        thermalMonitor.stop()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun request120HzDisplayMode() {
        runCatching {
            val d = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else null
            val supported = d?.supportedModes ?: return
            val best120 = supported
                .filter { it.refreshRate >= 115f }
                .maxByOrNull { it.physicalWidth.toLong() * it.physicalHeight.toLong() }
                ?: supported.maxByOrNull { it.refreshRate }
            if (best120 != null) {
                window.attributes = window.attributes.apply {
                    preferredDisplayModeId = best120.modeId
                    preferredRefreshRate = best120.refreshRate
                }
            }
        }
    }
}
