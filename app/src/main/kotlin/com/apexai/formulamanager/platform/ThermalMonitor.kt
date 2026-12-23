package com.apexai.formulamanager.platform

import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThermalTier(val label: String, val reduceParticles: Boolean, val disableGlow: Boolean) {
    NORMAL("溫控正常", false, false),
    MODERATE("偏溫降效", true, false),
    SEVERE("過熱降載", true, true)
}

/**
 * Monitors device thermal status via PowerManager.addThermalStatusListener.
 * Automatically degrades non-critical particles/effects at THERMAL_STATUS_MODERATE+,
 * removes listener cleanly in onStop/onDestroy, and degrades gracefully if unsupported.
 */
class ThermalMonitor(context: Context) {
    private val powerManager: PowerManager? =
        runCatching { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }.getOrNull()

    private val _tier = MutableStateFlow(ThermalTier.NORMAL)
    val tier: StateFlow<ThermalTier> = _tier.asStateFlow()

    private var listener: PowerManager.OnThermalStatusChangedListener? = null
    private var registered: Boolean = false

    fun start() {
        val pm = powerManager ?: return
        if (registered) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val l = PowerManager.OnThermalStatusChangedListener { status ->
                    _tier.value = mapStatus(status)
                }
                pm.addThermalStatusListener(l)
                _tier.value = mapStatus(pm.currentThermalStatus)
                listener = l
                registered = true
            }.onFailure {
                _tier.value = ThermalTier.NORMAL
            }
        }
    }

    fun stop() {
        val pm = powerManager ?: return
        if (!registered) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listener?.let { l ->
                runCatching { pm.removeThermalStatusListener(l) }
            }
        }
        listener = null
        registered = false
    }

    private fun mapStatus(status: Int): ThermalTier = when {
        status >= PowerManager.THERMAL_STATUS_SEVERE -> ThermalTier.SEVERE
        status >= PowerManager.THERMAL_STATUS_MODERATE -> ThermalTier.MODERATE
        else -> ThermalTier.NORMAL
    }
}
