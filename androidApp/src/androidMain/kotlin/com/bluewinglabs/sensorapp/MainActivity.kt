package com.bluewinglabs.sensorapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.bluewinglabs.sensorapp.navigation.SensorNavGraph
import com.bluewinglabs.sensorapp.ui.theme.SensorAppTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SensorAppTheme {
                SensorNavGraph()
            }
        }
    }
}
