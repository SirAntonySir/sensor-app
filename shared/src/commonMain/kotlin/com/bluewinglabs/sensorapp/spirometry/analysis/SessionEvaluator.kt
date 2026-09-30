package com.bluewinglabs.sensorapp.spirometry.analysis

data class SessionEvaluation(
    val acceptableCount: Int,
    val bestAttemptIndex: Int?,
    val reproducible: Boolean,
    val complete: Boolean,
    val attemptLimitReached: Boolean,
)

object SessionEvaluator {
    const val MIN_ACCEPTABLE = 3
    const val MAX_ATTEMPTS = 8
    const val REPRO_TOLERANCE_L = 0.150
    const val MIN_PAUSE_S = 30

    fun evaluate(attempts: List<Pair<SpiroMetrics, AttemptQuality>>): SessionEvaluation {
        val acceptable = attempts.withIndex().filter { it.value.second.acceptable }
        val best = acceptable.maxByOrNull { it.value.first.fvcL + it.value.first.fev1L }?.index
        val fvcs = acceptable.map { it.value.first.fvcL }.sortedDescending()
        val fev1s = acceptable.map { it.value.first.fev1L }.sortedDescending()
        val reproducible = fvcs.size >= 2 &&
            fvcs[0] - fvcs[1] <= REPRO_TOLERANCE_L &&
            fev1s[0] - fev1s[1] <= REPRO_TOLERANCE_L
        return SessionEvaluation(
            acceptableCount = acceptable.size,
            bestAttemptIndex = best,
            reproducible = reproducible,
            complete = acceptable.size >= MIN_ACCEPTABLE && reproducible,
            attemptLimitReached = attempts.size >= MAX_ATTEMPTS,
        )
    }
}
