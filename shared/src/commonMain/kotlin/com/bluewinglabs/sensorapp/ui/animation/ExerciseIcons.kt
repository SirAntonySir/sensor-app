package com.bluewinglabs.sensorapp.ui.animation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.bluewinglabs.sensorapp.ui.animation.candle.CandleIcon
import com.bluewinglabs.sensorapp.ui.animation.dandelion.DandelionIcon
import com.bluewinglabs.sensorapp.ui.animation.floatball.FloatBallIcon
import com.bluewinglabs.sensorapp.ui.animation.pinwheel.PinwheelIcon

/**
 * One entry per exercise that has real animation art bakeable into an icon.
 *
 * [slug] is the stable asset base name; [exerciseNames] are the exercise display
 * names that use it; [content] is the static composable that draws the subject.
 */
data class ExerciseIconSpec(
    val slug: String,
    val exerciseNames: List<String>,
    val content: @Composable (Modifier) -> Unit,
)

/**
 * Single source of truth mapping exercises to their prebaked icon art.
 *
 * The icon baker (desktop-only build tool) iterates this list to render each
 * [ExerciseIconSpec.content] to a PNG asset; the Android and iOS UIs use
 * [exerciseIconSlug] to decide whether an exercise has a baked icon and, if so,
 * which asset to load. Adding an icon = add a static `*Icon` composable + one
 * entry here + re-bake.
 */
val ExerciseIcons: List<ExerciseIconSpec> = listOf(
    ExerciseIconSpec("floatball", listOf("FloatBall")) { FloatBallIcon(modifier = it) },
    ExerciseIconSpec("windmill", listOf("Windmill")) { PinwheelIcon(modifier = it) },
    ExerciseIconSpec("candle", listOf("Candle")) { CandleIcon(modifier = it) },
    ExerciseIconSpec("dandelion", listOf("Dandelion")) { DandelionIcon(modifier = it) },
)

/** Asset slug for [exerciseName], or `null` if it has no baked icon. */
fun exerciseIconSlug(exerciseName: String): String? =
    ExerciseIcons.firstOrNull { exerciseName in it.exerciseNames }?.slug
