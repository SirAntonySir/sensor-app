package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroCaptureBuffer
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample

data class AttemptResult(
    val samples: List<SpiroSample>,
    val zeroBaselineHpa: Double,
    val exhaleStartNs: Long?,
    val exhaleEndNs: Long?,
    val peakOverpressureHpa: Double,
    // Forced inspiration RV -> TLC right after the blow (closes the flow-volume
    // loop); null when the user did not inhale within the wait timeout.
    val forcedInhaleStartNs: Long? = null,
    val forcedInhaleEndNs: Long? = null,
)

/**
 * One guided manoeuvre, spec §3 P1–P6, driven purely by samples. All timing
 * derives from SpiroSample.timestampNs. onSample returns the prompt events
 * the platform should render for this step.
 */
class GuidedAttemptMachine(
    private val policy: PromptPolicy,
    referencePeakHpa: Double? = null,
) {
    sealed interface Phase {
        data class Ready(val progress: Double) : Phase
        data class Zeroing(val progress: Double) : Phase
        data class Tidal(val cycles: Int) : Phase
        data class MaxInhale(val progress: Double) : Phase
        data class ForcedExhale(val sinceStartS: Double) : Phase
        data class ForcedInhale(val sinceStartS: Double) : Phase
        data class Recovery(val remainingS: Double) : Phase
        data object Done : Phase
        data object Aborted : Phase
    }

    private val refPeak = referencePeakHpa ?: GuidedTuning.REF_PEAK_FALLBACK_HPA
    private val capture = SpiroCaptureBuffer()
    private val startGesture = StartGestureDetector(GuidedTuning.GESTURE_FRACTION * refPeak)

    // Early-blow tracker: a sustained strong blow during the calm phases is an
    // eager manoeuvre, not an abort wish (field 2026-09-29 — the former abort
    // gesture silently ate real attempts). Abort now lives in the pauses and
    // the hardware back button only.
    private var blowOnsetNs = -1L
    private var blowPeakHpa = 0.0
    private var readyAnnounced = false

    // Timeouts repeat the step (with a retry announcement) before giving up
    // (field request 2026-09-29: idiotensicher, no silent aborts).
    private var stepRetries = 0

    var phase: Phase = Phase.Ready(0.0)
        private set
    var result: AttemptResult? = null
        private set

    /** Read-only view of the live-detected exhale onset (null before the blow). */
    val exhaleStartNsOrNull: Long? get() = exhaleStartNs

    val instructionDe: String
        get() = when (phase) {
            is Phase.Ready -> GuidedPromptsDe.READY
            is Phase.Zeroing -> GuidedPromptsDe.ZEROING
            is Phase.Tidal -> GuidedPromptsDe.TIDAL
            is Phase.MaxInhale -> GuidedPromptsDe.MAX_INHALE
            is Phase.ForcedExhale -> GuidedPromptsDe.EXHALE
            is Phase.ForcedInhale -> GuidedPromptsDe.FORCED_INHALE
            is Phase.Recovery -> GuidedPromptsDe.RECOVERY
            Phase.Done, Phase.Aborted -> ""
        }

    // Zeroing
    private var zeroStartNs = -1L
    private val zeroWindow = mutableListOf<Double>()
    private var zeroBaseline = 0.0
    private var lastCountdownSecond = 0

    // Tidal
    private var tidalEnteredNs = -1L
    private var cycles = 0
    private var tidalSide = 0

    // MaxInhale / ForcedExhale / Recovery state — used from Task 5 on
    private var inhaleEnteredNs = -1L
    private var inhaleMin = Double.MAX_VALUE
    private var inhaleMinNs = -1L
    private var exhaleEnteredNs = -1L
    private var exhaleStartNs: Long? = null
    private var exhaleEndNs: Long? = null
    private var lastEncourageNs = -1L
    private var peakOverpressure = 0.0
    private val plateauWindow = ArrayDeque<SpiroSample>()
    private var recoveryEnteredNs = -1L

    // ForcedInhale
    private var forcedInhaleEnteredNs = -1L
    private var forcedInhaleRefHpa = 0.0
    private var forcedInhaleMin = Double.MAX_VALUE
    private var forcedInhaleMinNs = -1L
    private var forcedInhaleStartNs: Long? = null
    private var forcedInhaleEndNs: Long? = null

    fun snapshotResult(): AttemptResult = AttemptResult(
        samples = capture.snapshot(),
        zeroBaselineHpa = if (zeroBaseline != 0.0) {
            zeroBaseline
        } else {
            capture.snapshot().firstOrNull()?.pressureHpa ?: 0.0
        },
        exhaleStartNs = exhaleStartNs,
        exhaleEndNs = exhaleEndNs,
        peakOverpressureHpa = peakOverpressure,
        forcedInhaleStartNs = forcedInhaleStartNs,
        forcedInhaleEndNs = forcedInhaleEndNs,
    )

    fun onSample(s: SpiroSample): List<PromptEvent> {
        capture.add(s)
        val events = mutableListOf<PromptEvent>()
        when (val p = phase) {
            is Phase.Ready -> stepReady(s, events)
            is Phase.Zeroing -> stepZeroing(s, events)
            is Phase.Tidal -> stepTidal(s, events)
            is Phase.MaxInhale -> stepMaxInhale(s, events)
            is Phase.ForcedExhale -> stepForcedExhale(s, events)
            is Phase.ForcedInhale -> stepForcedInhale(s, events)
            is Phase.Recovery -> stepRecovery(s, events)
            Phase.Done, Phase.Aborted -> Unit
        }
        return events
    }

    private fun stepReady(s: SpiroSample, events: MutableList<PromptEvent>) {
        if (!readyAnnounced) {
            readyAnnounced = true
            events += PromptEvent.Say(GuidedPromptsDe.READY)
        }
        if (startGesture.onSample(s.timestampNs, s.pressureHpa)) {
            phase = Phase.Zeroing(0.0)
            zeroStartNs = s.timestampNs
            zeroWindow.clear()
            lastCountdownSecond = 0
            events += PromptEvent.Tone(ToneKind.Confirm)
            events += PromptEvent.Haptic(HapticKind.Confirm)
        } else {
            phase = Phase.Ready(startGesture.progress)
        }
    }

    private fun stepZeroing(s: SpiroSample, events: MutableList<PromptEvent>) {
        val quietTolerance = GuidedTuning.ZERO_TOLERANCE_FRACTION * refPeak
        if (zeroWindow.isNotEmpty() &&
            kotlin.math.abs(s.pressureHpa - zeroWindow.average()) > quietTolerance
        ) {
            zeroWindow.clear()
            zeroStartNs = s.timestampNs
            lastCountdownSecond = 0
        }
        zeroWindow += s.pressureHpa
        val elapsedS = (s.timestampNs - zeroStartNs) / 1e9
        val second = elapsedS.toInt()
        if (second > lastCountdownSecond) {
            lastCountdownSecond = second
            events += PromptEvent.Tone(ToneKind.Countdown)
        }
        if (elapsedS >= GuidedTuning.ZEROING_S) {
            zeroBaseline = zeroWindow.average()
            cycles = 0
            tidalSide = 0
            tidalEnteredNs = s.timestampNs
            phase = Phase.Tidal(0)
            events += PromptEvent.Tone(ToneKind.Start)
            events += PromptEvent.Say(GuidedPromptsDe.TIDAL)
        } else {
            phase = Phase.Zeroing(elapsedS / GuidedTuning.ZEROING_S)
        }
    }

    private fun stepTidal(s: SpiroSample, events: MutableList<PromptEvent>) {
        if (earlyBlow(s, events)) return
        val d = s.pressureHpa - zeroBaseline
        val thr = GuidedTuning.TIDAL_FRACTION * refPeak
        if (d > thr) tidalSide = 1
        if (d < -thr && tidalSide == 1) {
            cycles++
            tidalSide = -1
        }
        // Exit only after the announcement had time to finish (instruction grace).
        val graceOver = (s.timestampNs - tidalEnteredNs) / 1e9 >= GuidedTuning.INSTRUCTION_GRACE_S
        if (cycles >= GuidedTuning.TIDAL_CYCLES && graceOver) {
            inhaleEnteredNs = s.timestampNs
            inhaleMin = Double.MAX_VALUE
            inhaleMinNs = -1L
            phase = Phase.MaxInhale(0.0)
            events += PromptEvent.Say(GuidedPromptsDe.MAX_INHALE)
        } else {
            phase = Phase.Tidal(cycles)
        }
    }

    private fun stepMaxInhale(s: SpiroSample, events: MutableList<PromptEvent>) {
        if (earlyBlow(s, events)) return
        if ((s.timestampNs - inhaleEnteredNs) / 1e9 > GuidedTuning.INHALE_WAIT_TIMEOUT_S) {
            retryInhaleOrAbort(s, events)
            return
        }
        if (s.pressureHpa < inhaleMin - GuidedTuning.INHALE_TOL_FRACTION * refPeak) {
            inhaleMin = s.pressureHpa
            inhaleMinNs = s.timestampNs
        }
        // Live bar: current inhale depth relative to the required drop.
        val requiredDrop = GuidedTuning.INHALE_DROP_FRACTION * refPeak
        val depthProgress = ((zeroBaseline - s.pressureHpa) / requiredDrop).coerceIn(0.0, 1.0)
        phase = Phase.MaxInhale(depthProgress)
        val deepEnough = inhaleMin < zeroBaseline - GuidedTuning.INHALE_DROP_FRACTION * refPeak
        val plateau = inhaleMinNs > 0 &&
            (s.timestampNs - inhaleMinNs) / 1e9 >= GuidedTuning.INHALE_PLATEAU_S
        // Exit only after the announcement had time to finish (instruction grace).
        val graceOver = (s.timestampNs - inhaleEnteredNs) / 1e9 >= GuidedTuning.INSTRUCTION_GRACE_S
        if (deepEnough && plateau && graceOver) {
            exhaleEnteredNs = s.timestampNs
            exhaleStartNs = null
            exhaleEndNs = null
            lastEncourageNs = s.timestampNs
            peakOverpressure = 0.0
            plateauWindow.clear()
            phase = Phase.ForcedExhale(0.0)
            events += PromptEvent.Say(GuidedPromptsDe.EXHALE)
        }
    }

    private fun stepForcedExhale(s: SpiroSample, events: MutableList<PromptEvent>) {
        val over = s.pressureHpa - zeroBaseline
        if (over > peakOverpressure) peakOverpressure = over

        if (exhaleStartNs == null) {
            if (over > GuidedTuning.EXHALE_START_FRACTION * refPeak) {
                exhaleStartNs = s.timestampNs
            } else if ((s.timestampNs - exhaleEnteredNs) / 1e9 > GuidedTuning.EXHALE_WAIT_TIMEOUT_S) {
                // No blow arrived: repeat the inhale step instead of aborting
                // (the inhale is long gone after 8 s anyway).
                retryInhaleOrAbort(s, events)
                return
            }
        }

        // §3 P5: Ansporn alle 1,5 s — policy decides speech vs tone (design §2).
        // Before the blow starts, repeat the start prompt ("Ausstoßen!"); after, the continuation.
        if ((s.timestampNs - lastEncourageNs) / 1e9 >= GuidedTuning.ENCOURAGE_INTERVAL_S) {
            lastEncourageNs = s.timestampNs
            events += when (policy) {
                PromptPolicy.ContinuousCoaching ->
                    // interrupt = false: repeats must not cut off a running announcement
                    // (QUEUE_FLUSH self-stuttering, field session 2026-09-29).
                    if (exhaleStartNs == null) {
                        PromptEvent.Say(GuidedPromptsDe.EXHALE, interrupt = false)
                    } else {
                        PromptEvent.Say(GuidedPromptsDe.EXHALE_MORE, interrupt = false)
                    }
                PromptPolicy.PausesOnly -> PromptEvent.Tone(ToneKind.Encourage)
            }
        }

        val start = exhaleStartNs ?: return
        val sinceStartS = (s.timestampNs - start) / 1e9
        phase = Phase.ForcedExhale(sinceStartS)

        // Live end-of-exhale (transition-only, spec §7 layering). Scale-free:
        // the trailing-second pressure gain is compared against a FRACTION of
        // this attempt's own peak overpressure, never an absolute hPa value.
        // A real box produces ~10 hPa peaks, not the synthetic-k 400 hPa — an
        // absolute threshold truncated real blows at the earliest gate
        // (field session 2026-09-29, see realBoxBlowIsNotTruncatedAtOneSecond).
        plateauWindow.addLast(s)
        var oneSecondAgo: SpiroSample? = null
        while (plateauWindow.isNotEmpty() &&
            (s.timestampNs - plateauWindow.first().timestampNs) / 1e9 > 1.0
        ) {
            oneSecondAgo = plateauWindow.removeFirst()
        }
        val liveGainHpa = oneSecondAgo?.let { s.pressureHpa - it.pressureHpa }
        val gainFloorHpa = GuidedTuning.LIVE_PLATEAU_PEAK_FRACTION * peakOverpressure
        val plateauReached = sinceStartS >= GuidedTuning.LIVE_MIN_EXHALE_S &&
            liveGainHpa != null && liveGainHpa < gainFloorHpa
        if (plateauReached || sinceStartS >= GuidedTuning.EXHALE_MAX_S) {
            exhaleEndNs = s.timestampNs
            // Reference = highest box pressure of the trailing second: if the user
            // already started breathing in, the drop is measured from before it.
            forcedInhaleRefHpa = maxOf(s.pressureHpa, plateauWindow.maxOf { it.pressureHpa })
            forcedInhaleEnteredNs = s.timestampNs
            forcedInhaleMin = Double.MAX_VALUE
            forcedInhaleMinNs = -1L
            forcedInhaleStartNs = null
            forcedInhaleEndNs = null
            phase = Phase.ForcedInhale(0.0)
            events += PromptEvent.Say(GuidedPromptsDe.FORCED_INHALE)
        }
    }

    /**
     * P5b: forced inspiration RV -> TLC, closing the flow-volume loop. Starts on a
     * clear drop from the end-of-exhale pressure, ends on an inhale plateau like
     * P4. Never aborts: no inhale within the timeout just skips to Recovery.
     * Note: the box leaks while it holds the exhaled overpressure (E3), so the
     * measured inspiration will not land exactly back at TLC.
     */
    private fun stepForcedInhale(s: SpiroSample, events: MutableList<PromptEvent>) {
        val sinceEnteredS = (s.timestampNs - forcedInhaleEnteredNs) / 1e9
        val start = forcedInhaleStartNs
        if (start == null) {
            val drop = forcedInhaleRefHpa - s.pressureHpa
            if (drop > GuidedTuning.FORCED_INHALE_START_FRACTION * peakOverpressure.coerceAtLeast(refPeak * 0.1)) {
                forcedInhaleStartNs = s.timestampNs
            } else if (sinceEnteredS > GuidedTuning.FORCED_INHALE_WAIT_S) {
                enterRecovery(s, events)
                return
            }
            phase = Phase.ForcedInhale(0.0)
            if (forcedInhaleStartNs == null) return
        }
        val since = (s.timestampNs - forcedInhaleStartNs!!) / 1e9
        phase = Phase.ForcedInhale(since)
        if (s.pressureHpa < forcedInhaleMin - GuidedTuning.INHALE_TOL_FRACTION * refPeak) {
            forcedInhaleMin = s.pressureHpa
            forcedInhaleMinNs = s.timestampNs
        }
        val plateau = forcedInhaleMinNs > 0 &&
            (s.timestampNs - forcedInhaleMinNs) / 1e9 >= GuidedTuning.INHALE_PLATEAU_S
        if (plateau || since >= GuidedTuning.FORCED_INHALE_MAX_S) {
            forcedInhaleEndNs = s.timestampNs
            enterRecovery(s, events)
        }
    }

    private fun enterRecovery(s: SpiroSample, events: MutableList<PromptEvent>) {
        recoveryEnteredNs = s.timestampNs
        phase = Phase.Recovery(GuidedTuning.RECOVERY_S)
        events += PromptEvent.Say(GuidedPromptsDe.RECOVERY)
    }

    private fun stepRecovery(s: SpiroSample, events: MutableList<PromptEvent>) {
        val remaining = GuidedTuning.RECOVERY_S - (s.timestampNs - recoveryEnteredNs) / 1e9
        if (remaining <= 0.0) {
            result = snapshotResult()
            phase = Phase.Done
        } else {
            phase = Phase.Recovery(remaining)
        }
    }

    /** Repeat the inhale step (max STEP_RETRY_MAX times), then give up. */
    private fun retryInhaleOrAbort(s: SpiroSample, events: MutableList<PromptEvent>) {
        if (stepRetries < GuidedTuning.STEP_RETRY_MAX) {
            stepRetries++
            inhaleEnteredNs = s.timestampNs
            inhaleMin = Double.MAX_VALUE
            inhaleMinNs = -1L
            exhaleStartNs = null
            exhaleEndNs = null
            phase = Phase.MaxInhale(0.0)
            events += PromptEvent.Say(GuidedPromptsDe.RETRY_INHALE)
        } else {
            abort()
        }
    }

    /**
     * Sustained strong overpressure in a calm phase = the user already blows.
     * Reroute into ForcedExhale with the exhale start at the BLOW ONSET so the
     * peak flow is inside the analysis window. Bypasses the instruction grace
     * (data beats pacing).
     */
    private fun earlyBlow(s: SpiroSample, events: MutableList<PromptEvent>): Boolean {
        val over = s.pressureHpa - zeroBaseline
        if (over > GuidedTuning.GESTURE_FRACTION * refPeak) {
            if (blowOnsetNs < 0) blowOnsetNs = s.timestampNs
            if (over > blowPeakHpa) blowPeakHpa = over
            if ((s.timestampNs - blowOnsetNs) / 1e9 >= GuidedTuning.EARLY_EXHALE_HOLD_S) {
                exhaleEnteredNs = blowOnsetNs
                exhaleStartNs = blowOnsetNs
                exhaleEndNs = null
                lastEncourageNs = s.timestampNs
                peakOverpressure = blowPeakHpa
                plateauWindow.clear()
                phase = Phase.ForcedExhale((s.timestampNs - blowOnsetNs) / 1e9)
                events += PromptEvent.Say(GuidedPromptsDe.EXHALE)
                blowOnsetNs = -1L
                blowPeakHpa = 0.0
                return true
            }
        } else {
            blowOnsetNs = -1L
            blowPeakHpa = 0.0
        }
        return false
    }

    private fun abort() {
        result = snapshotResult()
        phase = Phase.Aborted
    }
}
