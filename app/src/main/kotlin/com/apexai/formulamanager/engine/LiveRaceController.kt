package com.apexai.formulamanager.engine

import com.apexai.simcore.ai.RacecraftEngine
import com.apexai.simcore.model.CarStatus
import com.apexai.simcore.model.FlagStatus
import com.apexai.simcore.model.PushMode
import com.apexai.simcore.model.RaceEventLog
import com.apexai.simcore.model.RaceLapRecord
import com.apexai.simcore.model.RaceResult
import com.apexai.simcore.model.StrategyGenome
import com.apexai.simcore.model.TeamOrderType
import com.apexai.simcore.model.TyreCompound
import com.apexai.simcore.model.WeatherCondition
import com.apexai.simcore.physics.RaceEngine
import com.apexai.simcore.strategy.AdvisorRecommendation
import com.apexai.simcore.strategy.SmartAutoAdvisor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.math.PI

enum class SimSpeed(val multiplier: Int, val label: String) {
    PAUSE(0, "II"),
    X1(1, "1x"),
    X2(2, "2x"),
    X4(4, "4x"),
    X16(16, "16x")
}

/**
 * Pre-allocated double-buffered pose snapshot read ONLY inside Compose Canvas Draw Phase
 * to deliver smooth 120fps interpolation with ZERO outer Compose recomposition.
 */
class RenderSnapshot(val carCount: Int) {
    @Volatile var alpha: Float = 0f
    @Volatile var trackWetness: Float = 0f
    @Volatile var racingLineDryness: Float = 1f
    @Volatile var isRaining: Boolean = false
    @Volatile var heavyRain: Boolean = false
    @Volatile var flagStatus: FlagStatus = FlagStatus.GREEN
    @Volatile var seq: Long = 0L

    val prevX = FloatArray(carCount)
    val prevY = FloatArray(carCount)
    val prevHeading = FloatArray(carCount)
    val currX = FloatArray(carCount)
    val currY = FloatArray(carCount)
    val currHeading = FloatArray(carCount)
    val drsActive = BooleanArray(carCount)
    val braking = BooleanArray(carCount)
    val inPit = BooleanArray(carCount)
    val dnf = BooleanArray(carCount)
    val blueFlag = BooleanArray(carCount)
    val tyreCompound = IntArray(carCount) // ordinal
    val teamColorArgb = IntArray(carCount)
    val driverCodes = Array(carCount) { "" }
    val driverIds = Array(carCount) { "" }
    val positions = IntArray(carCount)

    /** Pure wrap-around angle interpolation helper (unit-tested). */
    companion object {
        fun interpolateAngle(a: Float, b: Float, alpha: Float): Float {
            var diff = b - a
            while (diff > PI.toFloat()) diff -= (2.0 * PI).toFloat()
            while (diff < -PI.toFloat()) diff += (2.0 * PI).toFloat()
            return a + diff * alpha
        }

        fun interpolateCoord(a: Float, b: Float, alpha: Float): Float = a + (b - a) * alpha
    }
}

data class HudDriverRow(
    val driverId: String,
    val driverCode: String,
    val driverName: String,
    val teamId: String,
    val teamShort: String,
    val teamColorHex: String,
    val isPlayerTeam: Boolean,
    val carNumber: Int,
    val position: Int,
    val status: CarStatus,
    val compound: TyreCompound,
    val tyreWear: Float,
    val tyreTempC: Float,
    val fuelKg: Float,
    val ersCharge: Float,
    val speedKmh: Float,
    val gapSeconds: Double,
    val intervalSeconds: Double,
    val lastLapSeconds: Double,
    val bestLapSeconds: Double,
    val pitStops: Int,
    val pitRequested: Boolean,
    val inPitLane: Boolean,
    val drsActive: Boolean,
    val penaltiesSeconds: Int,
    val frontWingDamage: Float,
    val pushMode: PushMode,
    val teamOrder: TeamOrderType,
    val orderDisobeyed: Boolean,
    val autoStrategyEnabled: Boolean,
    val distinctDryUsed: Int,
    val genome: StrategyGenome,
    val lapHistory: List<RaceLapRecord>,
    val throttleTrace: FloatArray,
    val brakeTrace: FloatArray,
    val speedTrace: FloatArray,
    val tyreTempTrace: FloatArray,
    val tyreWearTrace: FloatArray,
    val sectorOffsets: FloatArray
)

data class RaceHudSnapshot(
    val trackId: String,
    val trackName: String,
    val currentLap: Int,
    val totalLaps: Int,
    val elapsedSeconds: Double,
    val weatherCondition: WeatherCondition,
    val forecastCondition: WeatherCondition,
    val trackWetness: Double,
    val racingLineDryness: Double,
    val trackTempC: Double,
    val flagStatus: FlagStatus,
    val declaredWetRace: Boolean,
    val fastestLapCode: String?,
    val fastestLapSeconds: Double,
    val rows: List<HudDriverRow>,
    val recentEvents: List<RaceEventLog>,
    val advisorByPlayerDriver: Map<String, AdvisorRecommendation?>,
    val simSpeed: SimSpeed,
    val finished: Boolean
)

/**
 * Runs RaceEngine's 60Hz fixed-timestep loop on a dedicated single-threaded CoroutineDispatcher.
 * Separates 120fps Draw-Phase interpolation snapshots from throttled 6.6Hz Compose HUD updates.
 */
class LiveRaceController(
    val engine: RaceEngine,
    val racecraftEngine: RacecraftEngine,
    private val displayTrackName: String,
    private val onRaceFinished: (RaceResult, Map<String, Double>) -> Unit
) {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "apex-sim-60hz").apply { priority = Thread.NORM_PRIORITY + 1 }
    }
    private val simDispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + simDispatcher)

    private val carCount = engine.cars.size
    private val buffers = arrayOf(RenderSnapshot(carCount), RenderSnapshot(carCount))
    @Volatile private var activeBufferIdx = 0
    val activeRenderSnapshot: RenderSnapshot get() = buffers[activeBufferIdx]

    @Volatile private var simSpeed: SimSpeed = SimSpeed.X1
    @Volatile private var finishRequested: Boolean = false
    @Volatile private var accumulator: Double = 0.0
    @Volatile private var finishedDispatched: Boolean = false

    private val _hudState = MutableStateFlow(buildHudSnapshot())
    val hudState: StateFlow<RaceHudSnapshot> = _hudState.asStateFlow()

    private var loopJob: Job? = null

    init {
        // Initialize color & metadata arrays once
        for (buf in buffers) {
            for (i in 0 until carCount) {
                val c = engine.cars[i]
                buf.teamColorArgb[i] = runCatching {
                    android.graphics.Color.parseColor(c.team.primaryColorHex)
                }.getOrDefault(0xFF00E5FF.toInt())
                buf.driverCodes[i] = c.driver.code
                buf.driverIds[i] = c.driver.id
            }
        }
        publishRenderSnapshot(0f)
    }

    fun start() {
        if (loopJob != null) return
        loopJob = scope.launch {
            var lastNs = System.nanoTime()
            var lastHudMs = System.currentTimeMillis()

            while (isActive && !engine.raceFinished) {
                val nowNs = System.nanoTime()
                val rawDt = ((nowNs - lastNs) / 1_000_000_000.0).coerceIn(0.0, 0.05)
                lastNs = nowNs

                if (finishRequested) {
                    finishRequested = false
                    while (!engine.raceFinished && engine.tickCount < 260_000L) {
                        engine.step(RaceEngine.FIXED_DT)
                    }
                    accumulator = 0.0
                    publishRenderSnapshot(1f)
                    _hudState.value = buildHudSnapshot()
                    dispatchFinishIfNeeded()
                    break
                }

                val speed = simSpeed
                if (speed == SimSpeed.PAUSE) {
                    publishRenderSnapshot((accumulator / RaceEngine.FIXED_DT).toFloat().coerceIn(0f, 1f))
                    delay(16L)
                    continue
                }

                // Cap steps per frame chunk at 16x to keep frame pacing smooth & low heat
                accumulator += rawDt * speed.multiplier
                val maxSteps = when (speed) {
                    SimSpeed.X16 -> 24
                    SimSpeed.X4 -> 8
                    else -> 4
                }
                var steps = 0
                while (accumulator >= RaceEngine.FIXED_DT && steps < maxSteps && !engine.raceFinished) {
                    engine.step(RaceEngine.FIXED_DT)
                    accumulator -= RaceEngine.FIXED_DT
                    steps++
                }
                if (accumulator > RaceEngine.FIXED_DT * 2.0) {
                    accumulator = RaceEngine.FIXED_DT
                }

                val alpha = (accumulator / RaceEngine.FIXED_DT).toFloat().coerceIn(0f, 1f)
                publishRenderSnapshot(alpha)

                // Throttle HUD text & telemetry chart updates to ~6.6Hz (150ms)
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastHudMs >= 150L || engine.raceFinished) {
                    lastHudMs = nowMs
                    _hudState.value = buildHudSnapshot()
                }

                if (engine.raceFinished) {
                    dispatchFinishIfNeeded()
                    break
                }

                delay(4L)
            }
        }
    }

    private fun dispatchFinishIfNeeded() {
        if (finishedDispatched) return
        finishedDispatched = true
        val res = engine.buildResult()
        _hudState.value = buildHudSnapshot()
        onRaceFinished(res, racecraftEngine.rivalryDeltas.toMap())
    }

    private fun publishRenderSnapshot(alpha: Float) {
        val nextIdx = 1 - activeBufferIdx
        val buf = buffers[nextIdx]
        buf.alpha = alpha
        buf.trackWetness = engine.weather.trackWetness.toFloat()
        buf.racingLineDryness = engine.weather.racingLineDryness.toFloat()
        buf.isRaining = engine.weather.currentCondition != WeatherCondition.DRY
        buf.heavyRain = engine.weather.currentCondition == WeatherCondition.HEAVY_RAIN
        buf.flagStatus = engine.flagStatus

        for (i in 0 until carCount) {
            val c = engine.cars[i]
            buf.prevX[i] = c.prevWorldX.toFloat()
            buf.prevY[i] = c.prevWorldY.toFloat()
            buf.prevHeading[i] = c.prevHeading.toFloat()
            buf.currX[i] = c.worldX.toFloat()
            buf.currY[i] = c.worldY.toFloat()
            buf.currHeading[i] = c.heading.toFloat()
            buf.drsActive[i] = c.drsActive
            buf.braking[i] = c.brake > 0.25
            buf.inPit[i] = c.inPitLane
            buf.dnf[i] = c.status == CarStatus.DNF
            buf.blueFlag[i] = c.blueFlagActive
            buf.tyreCompound[i] = c.compound.ordinal
            buf.positions[i] = c.position
        }
        buf.seq++
        activeBufferIdx = nextIdx
    }

    private fun buildHudSnapshot(): RaceHudSnapshot {
        val rows = ArrayList<HudDriverRow>(carCount)
        val advisors = LinkedHashMap<String, AdvisorRecommendation?>()
        for (pos in 0 until carCount) {
            val c = engine.cars[engine.orderIndices[pos]]
            if (c.team.isPlayerTeam && c.status == CarStatus.RACING) {
                advisors[c.driver.id] = SmartAutoAdvisor.evaluate(engine, c)
            }
            rows.add(
                HudDriverRow(
                    driverId = c.driver.id,
                    driverCode = c.driver.code,
                    driverName = c.driver.name,
                    teamId = c.team.id,
                    teamShort = c.team.shortName,
                    teamColorHex = c.team.primaryColorHex,
                    isPlayerTeam = c.team.isPlayerTeam,
                    carNumber = c.driver.carNumber,
                    position = c.position,
                    status = c.status,
                    compound = c.compound,
                    tyreWear = c.tyreWear.toFloat(),
                    tyreTempC = c.tyreTempC.toFloat(),
                    fuelKg = c.fuelKg.toFloat(),
                    ersCharge = c.ersCharge.toFloat(),
                    speedKmh = (c.v * 3.6).toFloat(),
                    gapSeconds = c.gapToLeaderSeconds,
                    intervalSeconds = c.intervalSeconds,
                    lastLapSeconds = c.lastLapSeconds,
                    bestLapSeconds = if (c.bestLapSeconds.isFinite()) c.bestLapSeconds else 0.0,
                    pitStops = c.pitStops,
                    pitRequested = c.pitRequested,
                    inPitLane = c.inPitLane,
                    drsActive = c.drsActive,
                    penaltiesSeconds = c.penaltiesSeconds,
                    frontWingDamage = c.frontWingDamage.toFloat(),
                    pushMode = c.pushMode,
                    teamOrder = c.teamOrder,
                    orderDisobeyed = c.orderDisobeyed,
                    autoStrategyEnabled = c.autoStrategyEnabled,
                    distinctDryUsed = c.distinctDryCompoundsUsed(),
                    genome = c.driver.genome,
                    lapHistory = c.lapHistory.toList(),
                    throttleTrace = unwrapRingBuffer(c.throttleTrace, c.traceCursor),
                    brakeTrace = unwrapRingBuffer(c.brakeTrace, c.traceCursor),
                    speedTrace = unwrapRingBuffer(c.speedTrace, c.traceCursor),
                    tyreTempTrace = unwrapRingBuffer(c.tyreTempTrace, c.traceCursor),
                    tyreWearTrace = unwrapRingBuffer(c.tyreWearTrace, c.traceCursor),
                    sectorOffsets = c.averageSectorOffsets()
                )
            )
        }
        val flCode = engine.fastestLapDriverId?.let { id -> engine.findCar(id)?.driver?.code }
        return RaceHudSnapshot(
            trackId = engine.trackLut.definition.id,
            trackName = displayTrackName,
            currentLap = engine.leaderLap,
            totalLaps = engine.config.totalLaps,
            elapsedSeconds = engine.elapsedTime,
            weatherCondition = engine.weather.currentCondition,
            forecastCondition = engine.weather.forecastCondition(engine.leaderLap, 2),
            trackWetness = engine.weather.trackWetness,
            racingLineDryness = engine.weather.racingLineDryness,
            trackTempC = engine.weather.trackTempC,
            flagStatus = engine.flagStatus,
            declaredWetRace = engine.weather.isDeclaredWetRace(),
            fastestLapCode = flCode,
            fastestLapSeconds = if (engine.fastestLapSeconds.isFinite()) engine.fastestLapSeconds else 0.0,
            rows = rows,
            recentEvents = engine.events.takeLast(12).reversed(),
            advisorByPlayerDriver = advisors,
            simSpeed = simSpeed,
            finished = engine.raceFinished
        )
    }

    private fun unwrapRingBuffer(buf: FloatArray, cursor: Int): FloatArray {
        val out = FloatArray(buf.size)
        val n = buf.size
        for (i in 0 until n) {
            out[i] = buf[(cursor + i) % n]
        }
        return out
    }

    // ---- Thread-safe commands posted to the single simulation thread ----
    fun setSpeed(speed: SimSpeed) {
        simSpeed = speed
        scope.launch { _hudState.value = buildHudSnapshot() }
    }

    fun headlessFinishRace() {
        finishRequested = true
    }

    fun setPushMode(driverId: String, mode: PushMode) {
        scope.launch {
            engine.setPushMode(driverId, mode)
            _hudState.value = buildHudSnapshot()
        }
    }

    fun requestPitStop(driverId: String, compound: TyreCompound) {
        scope.launch {
            engine.requestPitStop(driverId, compound)
            engine.logEvent(engine.leaderLap, "Team call: ${engine.findCar(driverId)?.driver?.code ?: ""} BOX for ${compound.shortCode}", "STRATEGY")
            _hudState.value = buildHudSnapshot()
        }
    }

    fun setTeamOrder(driverId: String, order: TeamOrderType) {
        scope.launch {
            engine.setTeamOrder(driverId, order)
            _hudState.value = buildHudSnapshot()
        }
    }

    fun setAutoStrategy(driverId: String, enabled: Boolean) {
        scope.launch {
            engine.setAutoStrategy(driverId, enabled)
            _hudState.value = buildHudSnapshot()
        }
    }

    fun adoptAdvisor(driverId: String, rec: AdvisorRecommendation) {
        scope.launch {
            rec.suggestedPitCompound?.let { engine.requestPitStop(driverId, it) }
            rec.suggestedPushMode?.let { engine.setPushMode(driverId, it) }
            _hudState.value = buildHudSnapshot()
        }
    }

    fun dispose() {
        loopJob?.cancel()
        scope.cancel()
        executor.shutdownNow()
    }
}
