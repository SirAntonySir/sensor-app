package com.bluewinglabs.sensorapp.settings

import android.content.Context
import com.bluewinglabs.sensorapp.spirometry.guided.CalibrationSetting
import com.bluewinglabs.sensorapp.spirometry.guided.PromptPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persisted app settings backed by SharedPreferences. Currently just the
 * debug-only "force simulated sensor" flag, exposed as a [StateFlow] so Compose
 * recomposes when it changes.
 */
class AndroidAppSettings(context: Context) {

    private val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

    private val _forceMockSensor = MutableStateFlow(prefs.getBoolean(KEY_FORCE_MOCK, false))
    val forceMockSensor: StateFlow<Boolean> = _forceMockSensor.asStateFlow()

    fun setForceMockSensor(value: Boolean) {
        prefs.edit().putBoolean(KEY_FORCE_MOCK, value).apply()
        _forceMockSensor.value = value
    }

    private val _promptPolicy = MutableStateFlow(
        runCatching { PromptPolicy.valueOf(prefs.getString(KEY_PROMPT_POLICY, null) ?: "") }
            .getOrDefault(PromptPolicy.ContinuousCoaching),
    )
    val promptPolicy: StateFlow<PromptPolicy> = _promptPolicy.asStateFlow()

    fun setPromptPolicy(value: PromptPolicy) {
        prefs.edit().putString(KEY_PROMPT_POLICY, value.name).apply()
        _promptPolicy.value = value
    }

    private val _spiroReferencePeakHpa = MutableStateFlow(
        prefs.getFloat(KEY_SPIRO_REF_PEAK, -1f).takeIf { it > 0f }?.toDouble(),
    )
    val spiroReferencePeakHpa: StateFlow<Double?> = _spiroReferencePeakHpa.asStateFlow()

    fun setSpiroReferencePeakHpa(value: Double) {
        prefs.edit().putFloat(KEY_SPIRO_REF_PEAK, value.toFloat()).apply()
        _spiroReferencePeakHpa.value = value
    }

    private val _spiroCalibration = MutableStateFlow(
        run {
            val id = prefs.getString(KEY_SPIRO_CAL_ID, null)
            val k = prefs.getString(KEY_SPIRO_CAL_K, null)?.toDoubleOrNull()
            if (id != null && k != null && k > 0.0) CalibrationSetting(id, k) else null
        },
    )

    /** Developer litre factor (L/hPa) applied to attempts without their own calibration. */
    val spiroCalibration: StateFlow<CalibrationSetting?> = _spiroCalibration.asStateFlow()

    fun setSpiroCalibration(value: CalibrationSetting?) {
        prefs.edit().apply {
            if (value == null) {
                remove(KEY_SPIRO_CAL_ID)
                remove(KEY_SPIRO_CAL_K)
            } else {
                putString(KEY_SPIRO_CAL_ID, value.id)
                putString(KEY_SPIRO_CAL_K, value.kLPerHpaS.toString())
            }
        }.apply()
        _spiroCalibration.value = value
    }

    private companion object {
        const val KEY_SPIRO_CAL_ID = "spiro_cal_id"

        // v7 flow-meter factor in L/(hPa*s); the legacy L/hPa key "spiro_cal_k" is ignored.
        const val KEY_SPIRO_CAL_K = "spiro_cal_k_flow"

        const val KEY_FORCE_MOCK = "force_mock_sensor"
        const val KEY_PROMPT_POLICY = "spiro_prompt_policy"
        const val KEY_SPIRO_REF_PEAK = "spiro_reference_peak_hpa"
    }
}
