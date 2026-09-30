package com.cloudhaus.sensorapp.ui.platform

import com.cloudhaus.sensorapp.engine.CalibrationState
import com.cloudhaus.sensorapp.engine.ExhaleCalibrator
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Swift can't collect a Kotlin Flow directly: calls [onChange] on the main
 * thread for every calibration state. Cancel the returned job when done.
 */
fun watchCalibration(calibrator: ExhaleCalibrator, onChange: (CalibrationState) -> Unit): Job =
    createMainScope().launch { calibrator.state.collect { onChange(it) } }
