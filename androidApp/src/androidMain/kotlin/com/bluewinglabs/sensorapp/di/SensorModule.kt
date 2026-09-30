package com.bluewinglabs.sensorapp.di

import android.content.Context
import android.hardware.SensorManager
import com.bluewinglabs.sensorapp.sensor.AndroidSensorLogger
import com.bluewinglabs.sensorapp.sensor.AndroidSensorSourceProvider
import com.bluewinglabs.sensorapp.sensor.DebugSessionStore
import com.bluewinglabs.sensorapp.sensor.SensorLogger
import com.bluewinglabs.sensorapp.sensor.SensorSourceProvider
import com.bluewinglabs.sensorapp.settings.AndroidAppSettings
import com.bluewinglabs.sensorapp.spirometry.store.AndroidSpiroFileIo
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module
import java.io.File

val androidSensorModule = module {
    single<SensorSourceProvider> {
        val sensorManager = androidContext()
            .getSystemService(Context.SENSOR_SERVICE) as SensorManager
        AndroidSensorSourceProvider(sensorManager)
    }
    single<SensorLogger> { AndroidSensorLogger(androidContext()) }
    single { DebugSessionStore(File(androidContext().filesDir, "debug-sessions")) }
    single { AndroidAppSettings(androidContext()) }
    single { SpirometrySessionStore(AndroidSpiroFileIo(File(androidContext().filesDir, "spirometry"))) }
}
