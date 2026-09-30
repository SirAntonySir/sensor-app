package com.bluewinglabs.sensorapp.model

data class ExerciseUnit(
    val id: Int,
    val name: String,
    val exercises: List<String>,
    val completions: Int = 0,
    val isUnlocked: Boolean = false,
) {
    val medal: String?
        get() = when {
            completions >= 5 -> "\uD83E\uDD47" // gold
            completions == 4 -> "\uD83E\uDD48" // silver
            completions == 3 -> "\uD83E\uDD49" // bronze
            else -> null
        }

    companion object {
        val allUnits = listOf(
            // Unit 1: showcase of the exercises with prebaked animation icons.
            ExerciseUnit(1, "Warm Up", listOf("FloatBall", "Windmill", "Candle", "Dandelion"), isUnlocked = true),
            // Units 2-8: progression mixing breathing patterns with animated exercises.
            ExerciseUnit(2, "Find Your Rhythm", listOf("MIE", "4-0-4", "FloatBall")),
            ExerciseUnit(3, "Deep Focus", listOf("4-1-5", "Candle", "Windmill")),
            ExerciseUnit(4, "Steady Flow", listOf("4-2-5", "Windmill", "Dandelion")),
            ExerciseUnit(5, "Calm & Center", listOf("4-2-5", "Candle")),
            ExerciseUnit(6, "Endurance", listOf("4-7-11", "Windmill")),
            ExerciseUnit(7, "Inner Balance", listOf("4-3-5", "Windmill", "Candle")),
            ExerciseUnit(8, "Mastery", listOf("4-7-11", "Windmill", "Dandelion")),
        )
    }
}
