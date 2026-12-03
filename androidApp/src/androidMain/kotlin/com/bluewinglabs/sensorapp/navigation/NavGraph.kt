package com.bluewinglabs.sensorapp.navigation

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.bluewinglabs.sensorapp.ui.dashboard.DashboardScreen
import com.bluewinglabs.sensorapp.ui.debug.SensorDebugScreen
import com.bluewinglabs.sensorapp.ui.exercise.ExerciseScreen
import com.bluewinglabs.sensorapp.ui.settings.SettingsScreen
import com.bluewinglabs.sensorapp.ui.spirometry.GuidedMeasurementScreen
import com.bluewinglabs.sensorapp.ui.spirometry.SpiroSessionDetailScreen
import com.bluewinglabs.sensorapp.ui.spirometry.SpiroSessionListScreen
import com.bluewinglabs.sensorapp.ui.spirometry.SpirometryLabScreen
import com.bluewinglabs.sensorapp.ui.unit.UnitDetailScreen
import com.bluewinglabs.sensorapp.viewmodel.SensorViewModel

@Composable
fun SensorNavGraph(viewModel: SensorViewModel = viewModel()) {
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = "dashboard") {
        composable("dashboard") {
            DashboardScreen(
                viewModel = viewModel,
                onUnitClick = { unitId ->
                    navController.navigate("unit/$unitId")
                },
                onSettingsClick = { navController.navigate("settings") },
            )
        }
        composable("settings") {
            SettingsScreen(
                onBack = { navController.popBackStack() },
                onOpenSensorDebug = { navController.navigate("debug") },
                onOpenSpiroLab = { navController.navigate("spiroLab") },
                onOpenSpiroGuided = { navController.navigate("spiroGuided") },
                onOpenSpiroSessions = { navController.navigate("spiroSessions") },
            )
        }
        composable("debug") {
            SensorDebugScreen(onBack = { navController.popBackStack() })
        }
        composable("spiroLab") {
            SpirometryLabScreen(onBack = { navController.popBackStack() })
        }
        composable("spiroGuided") {
            GuidedMeasurementScreen(onBack = { navController.popBackStack() })
        }
        composable("spiroSessions") {
            SpiroSessionListScreen(
                onBack = { navController.popBackStack() },
                onOpenSession = { navController.navigate("spiroSession/$it") },
            )
        }
        composable(
            "spiroSession/{id}",
            arguments = listOf(navArgument("id") { type = NavType.StringType }),
        ) { entry ->
            SpiroSessionDetailScreen(
                sessionId = entry.arguments?.getString("id") ?: "",
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            "unit/{unitId}",
            arguments = listOf(navArgument("unitId") { type = NavType.IntType }),
        ) { backStackEntry ->
            val unitId = backStackEntry.arguments?.getInt("unitId") ?: 1
            UnitDetailScreen(
                unitId = unitId,
                viewModel = viewModel,
                onExerciseClick = { exerciseName ->
                    navController.navigate("exercise/$unitId/$exerciseName")
                },
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            "exercise/{unitId}/{exerciseName}",
            arguments = listOf(
                navArgument("unitId") { type = NavType.IntType },
                navArgument("exerciseName") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val unitId = backStackEntry.arguments?.getInt("unitId") ?: 1
            val exerciseName = backStackEntry.arguments?.getString("exerciseName") ?: ""
            ExerciseScreen(
                exerciseName = exerciseName,
                unitId = unitId,
                viewModel = viewModel,
                onFinish = { navController.popBackStack("dashboard", inclusive = false) },
            )
        }
    }
}
