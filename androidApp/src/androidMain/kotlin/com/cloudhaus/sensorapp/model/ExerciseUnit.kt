package com.cloudhaus.sensorapp.model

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
            // Unit 1: exercises with prebaked animation icons.
            ExerciseUnit(1, "Unit 1", listOf("FloatBall", "Windmill", "Candle", "Dandelion"), isUnlocked = true),
            // Unit 2: breathing-pattern exercises (no bespoke icon yet).
            ExerciseUnit(2, "Unit 2", listOf("MIE", "4-0-4", "4-1-5", "4-2-5", "4-3-5", "4-7-11")),
        )
    }
}
