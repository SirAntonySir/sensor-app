package com.bluewinglabs.sensorapp.ui

import androidx.annotation.DrawableRes
import com.bluewinglabs.sensorapp.R
import com.bluewinglabs.sensorapp.ui.animation.exerciseIconSlug

/**
 * Drawable resource for [exerciseName]'s prebaked icon, or `null` if the
 * exercise has no baked art (caller should fall back to a generic icon).
 *
 * The slug comes from the shared [exerciseIconSlug] registry; only the
 * slug → `R.drawable` binding lives here.
 */
@DrawableRes
fun exerciseIconDrawable(exerciseName: String): Int? = when (exerciseIconSlug(exerciseName)) {
    "floatball" -> R.drawable.ic_exercise_floatball
    "windmill" -> R.drawable.ic_exercise_windmill
    "candle" -> R.drawable.ic_exercise_candle
    "dandelion" -> R.drawable.ic_exercise_dandelion
    else -> null
}
