package com.apexai.formulamanager.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.apexai.formulamanager.engine.LiveRaceController
import com.apexai.formulamanager.storage.SaveRepository
import com.apexai.simcore.ai.RacecraftEngine
import com.apexai.simcore.career.CareerManager
import com.apexai.simcore.career.CareerState
import com.apexai.simcore.career.DefaultRosterFactory
import com.apexai.simcore.career.RdRiskLevel
import com.apexai.simcore.career.RdSubsystem
import com.apexai.simcore.model.NamingOverridePack
import com.apexai.simcore.model.RaceResult
import com.apexai.simcore.model.TrainingFocus
import com.apexai.simcore.track.TrackRepository
import com.apexai.simcore.track.TrackSplineLut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface AppScreen {
    data object Hub : AppScreen
    data class LiveRace(
        val controller: LiveRaceController,
        val trackLut: TrackSplineLut
    ) : AppScreen
}

class GameViewModel(application: Application) : AndroidViewModel(application) {
    private val saveRepo = SaveRepository(application.filesDir)

    private val _career = MutableStateFlow(saveRepo.loadCareerOrNew())
    val career: StateFlow<CareerState> = _career.asStateFlow()

    private val _activeNamingPack = MutableStateFlow(saveRepo.loadNamingPack())
    val activeNamingPack: StateFlow<NamingOverridePack?> = _activeNamingPack.asStateFlow()

    private val _screen = MutableStateFlow<AppScreen>(AppScreen.Hub)
    val screen: StateFlow<AppScreen> = _screen.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private var pendingRaceResult: Pair<RaceResult, Map<String, Double>>? = null

    private fun updateAndSave(next: CareerState, message: String? = null) {
        _career.value = next
        if (message != null) _statusMessage.value = message
        viewModelScope.launch(Dispatchers.IO) {
            saveRepo.saveCareer(next)
        }
    }

    fun runQualifying() {
        if (_isBusy.value) return
        _isBusy.value = true
        viewModelScope.launch {
            val cur = _career.value
            val (next, qual) = withContext(Dispatchers.Default) {
                CareerManager.runQualifyingForCurrentRound(cur)
            }
            val p1 = qual.entries.firstOrNull()
            updateAndSave(next, "排位賽結束 — 桿位：${p1?.driverCode}（${"%.2f".format(p1?.bestLapSeconds ?: 0.0)}s）")
            _isBusy.value = false
        }
    }

    fun startLiveRace() {
        if (_isBusy.value) return
        var cur = _career.value
        if (cur.isSeasonComplete()) return

        // Automatically run qualifying if not run yet for this track
        val trackId = cur.currentTrackId()
        if (cur.lastQualifying?.trackId != trackId) {
            val (afterQ, _) = CareerManager.runQualifyingForCurrentRound(cur)
            cur = afterQ
            _career.value = cur
        }

        val trackDef = TrackRepository.loadTracks(_activeNamingPack.value).firstOrNull { it.id == trackId }
            ?: TrackRepository.loadDefaultTracks().first()
        val racecraft = RacecraftEngine(enableIncidents = true, enableAdvisorForAutoCars = true)
        val engine = CareerManager.buildRaceEngineForCurrentRound(cur, racecraft)
        val lut = engine.trackLut

        pendingRaceResult = null
        val controller = LiveRaceController(
            engine = engine,
            racecraftEngine = racecraft,
            displayTrackName = trackDef.name,
            onRaceFinished = { res, rivalryDeltas ->
                pendingRaceResult = res to rivalryDeltas
            }
        )
        _screen.value = AppScreen.LiveRace(controller, lut)
        controller.start()
    }

    fun exitLiveRaceToHub() {
        val currentScreen = _screen.value
        if (currentScreen is AppScreen.LiveRace) {
            currentScreen.controller.dispose()
        }
        val finished = pendingRaceResult
        pendingRaceResult = null
        if (finished != null) {
            val (res, deltas) = finished
            val next = CareerManager.applyRaceResult(_career.value, res, deltas, runAiRd = true)
            val winner = res.results.firstOrNull()
            updateAndSave(next, "正賽結束 — 冠軍：${winner?.driverCode ?: ""}（+${winner?.pointsAwarded ?: 0} 分）")
        }
        _screen.value = AppScreen.Hub
    }

    fun simWeekendHeadless() {
        if (_isBusy.value) return
        _isBusy.value = true
        viewModelScope.launch {
            val next = withContext(Dispatchers.Default) {
                CareerManager.simulateWeekendHeadless(_career.value)
            }
            val w = next.lastRaceResult?.results?.firstOrNull()
            updateAndSave(next, "第 ${next.currentRoundIndex} 站結束 — 冠軍：${w?.driverCode ?: ""}")
            _isBusy.value = false
        }
    }

    fun simSeasonHeadless() {
        if (_isBusy.value) return
        _isBusy.value = true
        viewModelScope.launch {
            val (next, summary) = withContext(Dispatchers.Default) {
                CareerManager.simulateSeasonHeadless(_career.value, advanceSeason = true)
            }
            val msg = summary?.let {
                "第 ${it.season} 季完成！年度車手：${it.wdcDriverName}｜年度車隊：${it.wccTeamName}${if (it.regulationReset) "［規則大改］" else ""}"
            } ?: "賽季完成！"
            updateAndSave(next, msg)
            _isBusy.value = false
        }
    }

    fun advanceToNextSeason() {
        if (_isBusy.value) return
        _isBusy.value = true
        viewModelScope.launch {
            val (next, summary) = withContext(Dispatchers.Default) {
                CareerManager.advanceToNextSeason(_career.value)
            }
            updateAndSave(next, "進入第 ${next.season} 季！上季冠軍：${summary.wdcDriverName}")
            _isBusy.value = false
        }
    }

    fun setDriverTrainingFocus(driverId: String, focus: TrainingFocus) {
        updateAndSave(CareerManager.setDriverTrainingFocus(_career.value, driverId, focus), "已切換訓練重心：${focus.label}")
    }

    fun signDriver(incomingId: String, replaceId: String) {
        updateAndSave(CareerManager.signDriverToPlayerTeam(_career.value, incomingId, replaceId), "車手簽約完成！")
    }

    fun runRdProject(sub: RdSubsystem, risk: RdRiskLevel) {
        val (next, res) = CareerManager.runPlayerRdProject(_career.value, sub, risk)
        updateAndSave(next, res.message)
    }

    fun redesignConcept() {
        val (next, msg) = CareerManager.runPlayerConceptRedesign(_career.value)
        updateAndSave(next, msg)
    }

    fun replaceComponent(component: String) {
        val (next, msg) = CareerManager.replacePlayerComponent(_career.value, component)
        updateAndSave(next, msg)
    }

    fun updatePrincipalMultiplier(value: Float) {
        val clamped = ((value * 10f).toInt() / 10f).coerceIn(1.0f, 2.5f)
        updateAndSave(_career.value.copy(principalImpactMultiplier = clamped))
    }

    fun updateDefaultRaceLaps(laps: Int) {
        updateAndSave(_career.value.copy(defaultRaceLaps = laps.coerceIn(12, 20)))
    }

    fun startNewCareer() {
        val seed = System.currentTimeMillis()
        val fresh = DefaultRosterFactory.createNewCareer(seed = seed)
        val applied = _activeNamingPack.value?.let { DefaultRosterFactory.applyNamingPack(fresh, it) } ?: fresh
        updateAndSave(applied, "已開始全新生涯存檔！")
    }

    // ---- SAF Save JSON Export / Import ----
    fun exportSaveToUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                    saveRepo.exportCareerToStream(_career.value, out).getOrThrow()
                } ?: error("無法開啟輸出檔案串流")
            }
            _statusMessage.value = if (res.isSuccess) "存檔 JSON 匯出成功！" else "匯出失敗：${res.exceptionOrNull()?.message}"
        }
    }

    fun importSaveFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                    saveRepo.importCareerFromStream(input).getOrThrow()
                } ?: error("無法開啟輸入檔案串流")
            }
            res.onSuccess { imported ->
                _career.value = imported
                saveRepo.saveCareer(imported)
                _statusMessage.value = "存檔匯入成功（第 ${imported.season} 季，第 ${imported.currentRoundIndex + 1} 站）！"
            }.onFailure { err ->
                _statusMessage.value = "存檔格式錯誤，已拒絕匯入：${err.message}"
            }
        }
    }

    // ---- Naming Override Pack (Option B) ----
    fun applyBundledRealStylePack() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val raw = getApplication<Application>().assets
                    .open("naming_packs/real_style_override.json")
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                val pack = saveRepo.decodeNamingPackJson(raw).getOrThrow()
                saveRepo.saveNamingPack(pack)
                _activeNamingPack.value = pack
                val updated = DefaultRosterFactory.applyNamingPack(_career.value, pack)
                updateAndSave(updated, "已套用名稱包：${pack.displayName}")
            }.onFailure {
                _statusMessage.value = "載入名稱包失敗：${it.message}"
            }
        }
    }

    fun resetDefaultNames() {
        saveRepo.clearNamingPack()
        _activeNamingPack.value = null
        val freshRef = DefaultRosterFactory.createNewCareer(seed = _career.value.masterSeed)
        val teamById = freshRef.teams.associateBy { it.id }
        val drvById = freshRef.drivers.associateBy { it.id }
        val restored = _career.value.copy(
            activeNamingPackId = "default",
            teams = _career.value.teams.map { t ->
                val base = teamById[t.id]
                if (base != null) t.copy(name = base.name, shortName = base.shortName, primaryColorHex = base.primaryColorHex) else t
            },
            drivers = _career.value.drivers.map { d ->
                val base = drvById[d.id]
                if (base != null) d.copy(name = base.name, code = base.code) else d
            }
        )
        updateAndSave(restored, "已恢復預設原創名稱包。")
    }

    fun importNamingPackFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val raw = getApplication<Application>().contentResolver.openInputStream(uri)?.use {
                    it.bufferedReader(Charsets.UTF_8).readText()
                } ?: error("無法讀取名稱包檔案")
                val pack = saveRepo.decodeNamingPackJson(raw).getOrThrow()
                saveRepo.saveNamingPack(pack)
                _activeNamingPack.value = pack
                val updated = DefaultRosterFactory.applyNamingPack(_career.value, pack)
                updateAndSave(updated, "已匯入名稱包：${pack.displayName}")
            }.onFailure {
                _statusMessage.value = "名稱包格式錯誤：${it.message}"
            }
        }
    }

    fun exportNamingPackTemplateToUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val raw = getApplication<Application>().assets
                    .open("naming_packs/real_style_override.json")
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                    out.bufferedWriter(Charsets.UTF_8).use { w ->
                        w.write(raw)
                        w.flush()
                    }
                } ?: error("無法開啟輸出檔案串流")
                _statusMessage.value = "已匯出可編輯的名稱包範本 JSON！"
            }.onFailure {
                _statusMessage.value = "範本匯出失敗：${it.message}"
            }
        }
    }

    override fun onCleared() {
        val s = _screen.value
        if (s is AppScreen.LiveRace) s.controller.dispose()
        super.onCleared()
    }
}
