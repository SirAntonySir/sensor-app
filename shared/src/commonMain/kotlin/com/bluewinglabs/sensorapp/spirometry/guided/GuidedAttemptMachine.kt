package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_BOX_TAU_S
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroCaptureBuffer
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.math.abs

data class AttemptResult(
    val samples: List<SpiroSample>,
    val zeroBaselineHpa: Double,
    val exhaleStartNs: Long?,
    val exhaleEndNs: Long?,
    val peakOverpressureHpa: Double,
    // Forced inspiration through the mouthpiece right after the blow (closes the
    // flow-volume loop); null when the person did not inhale within the wait.
    val forcedInhaleStartNs: Long? = null,
    val forcedInhaleEndNs: Long? = null,
)

/**
 * One open-circuit guided manoeuvre on the vented box (design 2026-11-29), driven purely by
 * samples plus the platform's speech-finished signal:
 *
 * Prepare (mouth off the mouthpiece, box zeroed, announcement) -> Armed (start tone; the
 * person inhales off the mouthpiece as long as needed, then seals and blows) -> ForcedExhale
 * (until the person inhales or the flow stops) -> ForcedInhale (until the flow stops or the
 * mouth comes off) -> Recovery.
 *
 * Phase changes read the vent flow `q = p + tau * dp/dt` ([VentFlow]); onSample returns the
 * prompt events the platform should render for this step.
 */
class GuidedAttemptMachine(
    private val policy: PromptPolicy,
    referencePeakHpa: Double? = null,
    boxTauS: Double = DEFAULT_BOX_TAU_S,
    private val attemptTag: String = "a",
) {
    sealed interface Phase {
        data class Prepare(val zeroProgress: Double) : Phase
        data class Armed(val waitedS: Double) : Phase
        data class ForcedExhale(val sinceStartS: Double) : Phase
        data class ForcedInhale(val sinceStartS: Double) : Phase
        data class Recovery(val remainingS: Double) : Phase
        data object Done : Phase
        data object Aborted : Phase
    }

    private val refPeak = referencePeakHpa ?: GuidedTuning.REF_PEAK_FALLBACK_HPA
    private val capture = SpiroCaptureBuffer()
    private val flow = VentFlow(boxTauS)

    var phase: Phase = Phase.Prepare(0.0)
        private set
    var result: AttemptResult? = null
        private set

    /** Read-only view of the live-detected exhale onset (null before the blow). */
    val exhaleStartNsOrNull: Long? get() = exhaleStartNs

    val instructionDe: String
        get() = when (phase) {
            is Phase.Prepare -> GuidedPromptsDe.PREPARE
            is Phase.Armed -> GuidedPromptsDe.ARMED
            is Phase.ForcedExhale -> GuidedPromptsDe.EXHALE
            is Phase.ForcedInhale -> GuidedPromptsDe.FORCED_INHALE
            is Phase.Recovery -> GuidedPromptsDe.RECOVERY
            Phase.Done, Phase.Aborted -> ""
        }

    // Speech gating: the announcement the flow waits for, and when it was emitted.
    private val spoken = mutableSetOf<String>()
    private var awaitedSpeechId: String? = null
    private var awaitedSpeechText = ""
    private var awaitedSpeechSinceNs = -1L
    private var stepRetries = 0

    // Prepare / zeroing
    private var prepareStartNs = -1L
    private var zeroStartNs = -1L
    private val zeroWindow = mutableListOf<Double>()
    private var prepareSum = 0.0
    private var prepareCount = 0
    private var zeroBaseline = 0.0
    private var zeroFrozen = false

    // Armed / exhale / inhale
    private var armedNs = -1L
    private var runStartNs = -1L
    private var exhaleStartNs: Long? = null
    private var exhaleEndNs: Long? = null
    private var peakOverpressure = 0.0
    private var peakFlow = 0.0
    private var lastEncourageNs = -1L
    private var quietSinceNs = -1L
    private var forcedInhaleEnteredNs = -1L
    private var forcedInhaleStartNs: Long? = null
    private var forcedInhaleEndNs: Long? = null
    private var peakSuction = 0.0
    private var nearZeroSinceNs = -1L
    private var recoveryEnteredNs = -1L

    /** The platform finished speaking (or dropped) the announcement with this id. */
    fun onSpeechFinished(id: String) {
        spoken += id
    }

    fun snapshotResult(): AttemptResult = AttemptResult(
        samples = capture.snapshot(),
        zeroBaselineHpa = if (zeroFrozen) zeroBaseline else capture.snapshot().firstOrNull()?.pressureHpa ?: 0.0,
        exhaleStartNs = exhaleStartNs,
        exhaleEndNs = exhaleEndNs,
        peakOverpressureHpa = peakOverpressure,
        forcedInhaleStartNs = forcedInhaleStartNs,
        forcedInhaleEndNs = forcedInhaleEndNs,
    )

    fun onSample(s: SpiroSample): List<PromptEvent> {
        capture.add(s)
        val events = mutableListOf<PromptEvent>()
        // The flow estimate needs an unbroken history, so it runs from the zero point on.
        val q = if (zeroFrozen) flow.next(s.timestampNs, s.pressureHpa - zeroBaseline) else 0.0
        when (phase) {
            is Phase.Prepare -> stepPrepare(s, events)
            is Phase.Armed -> stepArmed(s, q, events)
            is Phase.ForcedExhale -> stepForcedExhale(s, q, events)
            is Phase.ForcedInhale -> stepForcedInhale(s, q, events)
            is Phase.Recovery -> stepRecovery(s)
            Phase.Done, Phase.Aborted -> Unit
        }
        return events
    }

    private fun say(text: String, idSuffix: String, s: SpiroSample, events: MutableList<PromptEvent>) {
        val id = "$attemptTag-$idSuffix"
        awaitedSpeechId = id
        awaitedSpeechText = text
        awaitedSpeechSinceNs = s.timestampNs
        events += PromptEvent.Say(text, id = id)
    }

    private fun speechDone(s: SpiroSample): Boolean {
        val id = awaitedSpeechId ?: return true
        return id in spoken ||
            (s.timestampNs - awaitedSpeechSinceNs) / 1e9 >= GuidedTuning.speechFallbackS(awaitedSpeechText)
    }

    private fun stepPrepare(s: SpiroSample, events: MutableList<PromptEvent>) {
        if (prepareStartNs < 0) {
            prepareStartNs = s.timestampNs
            zeroStartNs = s.timestampNs
            say(GuidedPromptsDe.PREPARE, "prepare", s, events)
        }
        if (!zeroFrozen) updateZero(s)
        if (zeroFrozen && speechDone(s)) {
            armedNs = s.timestampNs
            runStartNs = -1L
            phase = Phase.Armed(0.0)
            events += PromptEvent.Tone(ToneKind.Start)
        } else {
            val progress = if (zeroFrozen) 1.0 else (s.timestampNs - zeroStartNs) / 1e9 / GuidedTuning.ZEROING_S
            phase = Phase.Prepare(progress.coerceIn(0.0, 1.0))
        }
    }

    /** Zero = average of a quiet ZEROING_S stretch; a box that never settles falls back to the average so far. */
    private fun updateZero(s: SpiroSample) {
        prepareSum += s.pressureHpa
        prepareCount++
        val tol = GuidedTuning.ZERO_TOLERANCE_FRACTION * refPeak
        if (zeroWindow.isNotEmpty() && abs(s.pressureHpa - zeroWindow.average()) > tol) {
            zeroWindow.clear()
            zeroStartNs = s.timestampNs
        }
        zeroWindow += s.pressureHpa
        when {
            (s.timestampNs - zeroStartNs) / 1e9 >= GuidedTuning.ZEROING_S -> freezeZero(zeroWindow.average())
            (s.timestampNs - prepareStartNs) / 1e9 >= GuidedTuning.PREPARE_ZERO_TIMEOUT_S ->
                freezeZero(prepareSum / prepareCount)
        }
    }

    private fun freezeZero(value: Double) {
        zeroBaseline = value
        zeroFrozen = true
    }

    /** True once [condition] has held for [holdS]; [runStartNs] then marks where it began. */
    private fun sustained(condition: Boolean, s: SpiroSample, holdS: Double): Boolean {
        if (!condition) {
            runStartNs = -1L
            return false
        }
        if (runStartNs < 0) runStartNs = s.timestampNs
        return (s.timestampNs - runStartNs) / 1e9 >= holdS
    }

    private fun stepArmed(s: SpiroSample, q: Double, events: MutableList<PromptEvent>) {
        if (sustained(q > GuidedTuning.FLOW_START_FRACTION * refPeak, s, GuidedTuning.FLOW_CONFIRM_S)) {
            exhaleStartNs = runStartNs
            runStartNs = -1L
            lastEncourageNs = s.timestampNs
            quietSinceNs = -1L
            phase = Phase.ForcedExhale((s.timestampNs - exhaleStartNs!!) / 1e9)
            stepForcedExhale(s, q, events)
            return
        }
        val waitedS = (s.timestampNs - armedNs) / 1e9
        if (waitedS < GuidedTuning.ARMED_WAIT_S) {
            phase = Phase.Armed(waitedS)
            return
        }
        if (stepRetries < GuidedTuning.STEP_RETRY_MAX) {
            stepRetries++
            say(GuidedPromptsDe.RETRY_INHALE, "retry-$stepRetries", s, events)
            phase = Phase.Prepare(1.0)
        } else {
            abort()
        }
    }

    private fun stepForcedExhale(s: SpiroSample, q: Double, events: MutableList<PromptEvent>) {
        val start = exhaleStartNs ?: return
        val over = s.pressureHpa - zeroBaseline
        if (over > peakOverpressure) peakOverpressure = over
        if (q > peakFlow) peakFlow = q
        val sinceStartS = (s.timestampNs - start) / 1e9
        phase = Phase.ForcedExhale(sinceStartS)

        if ((s.timestampNs - lastEncourageNs) / 1e9 >= GuidedTuning.ENCOURAGE_INTERVAL_S) {
            lastEncourageNs = s.timestampNs
            events += when (policy) {
                // interrupt = false: repeats must not cut off a running announcement.
                PromptPolicy.ContinuousCoaching -> PromptEvent.Say(GuidedPromptsDe.EXHALE_MORE, interrupt = false)
                PromptPolicy.PausesOnly -> PromptEvent.Tone(ToneKind.Encourage)
            }
        }

        // The person breathes in through the mouthpiece: the exhale ends where the inhale begins.
        if (sustained(q < -GuidedTuning.INHALE_FLOW_FRACTION * refPeak, s, GuidedTuning.FLOW_CONFIRM_S)) {
            exhaleEndNs = runStartNs
            forcedInhaleStartNs = runStartNs
            enterForcedInhale(s)
            return
        }
        // Flow stopped without an inhale: the exhale ends where the quiet second began.
        if (abs(q) < GuidedTuning.EXHALE_END_PEAK_FRACTION * peakFlow) {
            if (quietSinceNs < 0) quietSinceNs = s.timestampNs
        } else {
            quietSinceNs = -1L
        }
        val quiet = quietSinceNs >= 0 && (s.timestampNs - quietSinceNs) / 1e9 >= GuidedTuning.EXHALE_QUIET_S
        if (quiet || sinceStartS >= GuidedTuning.EXHALE_MAX_S) {
            exhaleEndNs = if (quiet) quietSinceNs else s.timestampNs
            enterForcedInhale(s)
            events += PromptEvent.Say(GuidedPromptsDe.FORCED_INHALE)
        }
    }

    private fun enterForcedInhale(s: SpiroSample) {
        forcedInhaleEnteredNs = s.timestampNs
        runStartNs = -1L
        peakSuction = 0.0
        nearZeroSinceNs = -1L
        phase = Phase.ForcedInhale(0.0)
    }

    /**
     * Waits for the inhale (FORCED_INHALE_WAIT_S), then ends on the PRESSURE: once the suction
     * stayed below INHALE_END_PEAK_FRACTION of its own peak (inhale stopped or mouth off). The
     * flow is not used for the end: taking the mouth off snaps the suction back, which q reads
     * as a positive spike, and the last part of the suction creeps back over seconds.
     */
    private fun stepForcedInhale(s: SpiroSample, q: Double, events: MutableList<PromptEvent>) {
        val over = s.pressureHpa - zeroBaseline
        val start = forcedInhaleStartNs
        if (start == null) {
            if (sustained(q < -GuidedTuning.INHALE_FLOW_FRACTION * refPeak, s, GuidedTuning.FLOW_CONFIRM_S)) {
                forcedInhaleStartNs = runStartNs
            } else if ((s.timestampNs - forcedInhaleEnteredNs) / 1e9 > GuidedTuning.FORCED_INHALE_WAIT_S) {
                enterRecovery(s, events)
            }
            return
        }
        val since = (s.timestampNs - start) / 1e9
        phase = Phase.ForcedInhale(since)
        if (-over > peakSuction) peakSuction = -over
        if (peakSuction > 0.0 && -over < GuidedTuning.INHALE_END_PEAK_FRACTION * peakSuction) {
            if (nearZeroSinceNs < 0) nearZeroSinceNs = s.timestampNs
        } else {
            nearZeroSinceNs = -1L
        }
        val settled = nearZeroSinceNs >= 0 && (s.timestampNs - nearZeroSinceNs) / 1e9 >= GuidedTuning.INHALE_SETTLE_S
        if (settled || since >= GuidedTuning.FORCED_INHALE_MAX_S) {
            forcedInhaleEndNs = if (settled) nearZeroSinceNs else s.timestampNs
            enterRecovery(s, events)
        }
    }

    private fun enterRecovery(s: SpiroSample, events: MutableList<PromptEvent>) {
        recoveryEnteredNs = s.timestampNs
        phase = Phase.Recovery(GuidedTuning.RECOVERY_S)
        events += PromptEvent.Say(GuidedPromptsDe.RECOVERY)
    }

    private fun stepRecovery(s: SpiroSample) {
        val remaining = GuidedTuning.RECOVERY_S - (s.timestampNs - recoveryEnteredNs) / 1e9
        if (remaining <= 0.0) {
            result = snapshotResult()
            phase = Phase.Done
        } else {
            phase = Phase.Recovery(remaining)
        }
    }

    private fun abort() {
        result = snapshotResult()
        phase = Phase.Aborted
    }
}
