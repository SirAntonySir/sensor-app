package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.LeakFit
import com.bluewinglabs.sensorapp.spirometry.analysis.LeakModel
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.store.BoxCheckMeta
import com.bluewinglabs.sensorapp.spirometry.store.BoxCheckStatus
import kotlin.math.abs
import kotlin.math.min

data class BoxCheckResult(val samples: List<SpiroSample>, val meta: BoxCheckMeta)

/**
 * Hands-free box check, run once per session before the first attempt: 2 s zeroing, blow
 * until the start-gesture bar is full, then hold (lips sealed) until the box has emptied
 * through its vent; the release decay gives the vent time constant (flow-meter box, v7).
 * Driven purely by sample timestamps.
 */
class BoxCheckMachine {
    sealed interface Phase {
        data object Settling : Phase
        data class Zeroing(val progress: Double) : Phase
        data class Blow(val progress: Double) : Phase
        data class Hold(val progress: Double) : Phase
        data object Done : Phase
    }

    // Fixed scale, never the stored forced-blow reference: the box check is a gentle blow.
    private val refPeak = GuidedTuning.BOX_CHECK_REF_HPA

    // Fed from the first sample so its slow baseline is ambient when the blow starts.
    private val startGesture = StartGestureDetector(GuidedTuning.GESTURE_FRACTION * refPeak)
    private val all = mutableListOf<SpiroSample>()
    private val zeroWindow = mutableListOf<Double>()
    private val holdSamples = mutableListOf<SpiroSample>()
    private var zeroStartNs = -1L
    private var zeroBaseline = 0.0
    private var zeroFrozen = false
    private var zeroFirstNs = -1L
    private var zeroSum = 0.0
    private var zeroCount = 0
    private var blowEnteredNs = -1L
    private var holdEnteredNs = -1L
    private var holdMaxOver = 0.0
    private var releasedSinceNs = -1L
    private var settleStartNs = -1L
    private var quietSinceNs = -1L
    private val settleWindow = mutableListOf<Double>()

    var phase: Phase = Phase.Settling
        private set
    var result: BoxCheckResult? = null
        private set

    val instructionDe: String
        get() = when (phase) {
            Phase.Settling -> GuidedPromptsDe.BOX_CLOSE
            is Phase.Zeroing -> GuidedPromptsDe.ZEROING
            is Phase.Blow -> GuidedPromptsDe.BOX_CHECK_BLOW
            is Phase.Hold -> GuidedPromptsDe.BOX_CHECK_HOLD
            Phase.Done -> ""
        }

    fun onSample(s: SpiroSample): List<PromptEvent> {
        if (phase == Phase.Done) return emptyList()
        all += s
        val gestureFull = startGesture.onSample(s.timestampNs, s.pressureHpa)
        val events = mutableListOf<PromptEvent>()
        when (phase) {
            Phase.Settling -> stepSettling(s, events)
            is Phase.Zeroing -> stepZeroing(s, events)
            is Phase.Blow -> stepBlow(s, gestureFull, events)
            is Phase.Hold -> stepHold(s, events)
            Phase.Done -> Unit
        }
        return events
    }

    /** Lets the lid settle: zeroing starts only after BOX_SETTLE_MIN_S and a quiet stretch. */
    private fun stepSettling(s: SpiroSample, events: MutableList<PromptEvent>) {
        if (settleStartNs < 0) {
            settleStartNs = s.timestampNs
            quietSinceNs = s.timestampNs
            events += PromptEvent.Say(GuidedPromptsDe.BOX_CLOSE)
        }
        val tol = GuidedTuning.ZERO_TOLERANCE_FRACTION * refPeak
        if (settleWindow.isNotEmpty() && abs(s.pressureHpa - settleWindow.average()) > tol) {
            settleWindow.clear()
            quietSinceNs = s.timestampNs
        }
        settleWindow += s.pressureHpa
        val elapsedS = (s.timestampNs - settleStartNs) / 1e9
        val quietS = (s.timestampNs - quietSinceNs) / 1e9
        val settled = elapsedS >= GuidedTuning.BOX_SETTLE_MIN_S && quietS >= GuidedTuning.BOX_SETTLE_QUIET_S
        if (settled || elapsedS >= GuidedTuning.BOX_SETTLE_MAX_S) {
            phase = Phase.Zeroing(0.0)
            events += PromptEvent.Say(GuidedPromptsDe.ZEROING)
        }
    }

    private fun stepZeroing(s: SpiroSample, events: MutableList<PromptEvent>) {
        if (zeroStartNs < 0) {
            zeroStartNs = s.timestampNs
            zeroFirstNs = s.timestampNs
        }
        if (!zeroFrozen) {
            zeroSum += s.pressureHpa
            zeroCount++
            if ((s.timestampNs - zeroFirstNs) / 1e9 > GuidedTuning.BOX_CHECK_ZERO_TIMEOUT_S) {
                // Never settled (breathing into the mouthpiece or noise): no way to tap out of the box.
                zeroBaseline = zeroSum / zeroCount
                finish(BoxCheckStatus.PoorFit, null)
                events += PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_FAILED)
                return
            }
            val tol = GuidedTuning.ZERO_TOLERANCE_FRACTION * refPeak
            if (zeroWindow.isNotEmpty() && abs(s.pressureHpa - zeroWindow.average()) > tol) {
                zeroWindow.clear()
                zeroStartNs = s.timestampNs
            }
            zeroWindow += s.pressureHpa
        }
        val elapsedS = (s.timestampNs - zeroStartNs) / 1e9
        if (!zeroFrozen && elapsedS >= GuidedTuning.ZEROING_S) {
            zeroBaseline = zeroWindow.average()
            zeroFrozen = true
        }
        // Leave only once the zeroing announcement had time to finish.
        if (zeroFrozen && elapsedS >= GuidedTuning.INSTRUCTION_GRACE_S) {
            blowEnteredNs = s.timestampNs
            phase = Phase.Blow(0.0)
            events += PromptEvent.Tone(ToneKind.Start)
            events += PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_BLOW)
        } else {
            phase = Phase.Zeroing(min(1.0, elapsedS / GuidedTuning.ZEROING_S))
        }
    }

    private fun stepBlow(s: SpiroSample, gestureFull: Boolean, events: MutableList<PromptEvent>) {
        if (gestureFull) {
            holdEnteredNs = s.timestampNs
            holdMaxOver = s.pressureHpa - zeroBaseline
            holdSamples += s
            phase = Phase.Hold(0.0)
            events += PromptEvent.Tone(ToneKind.Confirm)
            events += PromptEvent.Haptic(HapticKind.Confirm)
            events += PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_HOLD)
        } else if ((s.timestampNs - blowEnteredNs) / 1e9 > GuidedTuning.BOX_CHECK_BLOW_TIMEOUT_S) {
            finish(BoxCheckStatus.NoBlow, null)
            events += PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_FAILED)
        } else {
            phase = Phase.Blow(startGesture.progress)
        }
    }

    private fun stepHold(s: SpiroSample, events: MutableList<PromptEvent>) {
        holdSamples += s
        val over = s.pressureHpa - zeroBaseline
        if (over > holdMaxOver) holdMaxOver = over
        if (over < GuidedTuning.VENT_RELEASED_FRACTION * holdMaxOver) {
            if (releasedSinceNs < 0) releasedSinceNs = s.timestampNs
        } else {
            releasedSinceNs = -1L
        }
        val releasedS = if (releasedSinceNs < 0) 0.0 else (s.timestampNs - releasedSinceNs) / 1e9
        val sinceHoldS = (s.timestampNs - holdEnteredNs) / 1e9
        if (releasedS < GuidedTuning.VENT_RELEASED_S && sinceHoldS < GuidedTuning.BOX_CHECK_HOLD_MAX_S) {
            phase = Phase.Hold(min(1.0, sinceHoldS / GuidedTuning.BOX_CHECK_HOLD_MAX_S))
            return
        }
        val fit = LeakModel.fitVentTau(holdSamples, zeroBaseline)
        val status = when {
            fit == null || fit.r2 < GuidedTuning.VENT_MIN_R2 -> BoxCheckStatus.PoorFit
            fit.tauS > GuidedTuning.VENT_TAU_MAX_S -> BoxCheckStatus.Blocked
            fit.tauS >= GuidedTuning.VENT_TAU_MIN_S -> BoxCheckStatus.Ok
            else -> BoxCheckStatus.PoorFit
        }
        finish(status, fit)
        events += PromptEvent.Say(
            when (status) {
                BoxCheckStatus.Ok -> GuidedPromptsDe.BOX_CHECK_OK
                BoxCheckStatus.Blocked -> GuidedPromptsDe.BOX_CHECK_BLOCKED
                else -> GuidedPromptsDe.BOX_CHECK_FAILED
            },
        )
    }

    private fun finish(status: BoxCheckStatus, fit: LeakFit?) {
        result = BoxCheckResult(
            samples = all.toList(),
            meta = BoxCheckMeta(status, zeroBaseline, fit?.tauS, fit?.r2),
        )
        phase = Phase.Done
    }
}
