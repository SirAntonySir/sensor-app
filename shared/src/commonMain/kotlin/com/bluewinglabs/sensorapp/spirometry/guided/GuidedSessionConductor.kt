package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.AttemptQuality
import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_BOX_TAU_S
import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_K_L_PER_HPA_S
import com.bluewinglabs.sensorapp.spirometry.analysis.ManoeuvreAnalyzer
import com.bluewinglabs.sensorapp.spirometry.analysis.QualityChecker
import com.bluewinglabs.sensorapp.spirometry.analysis.SPIRO_ANALYSIS_VERSION
import com.bluewinglabs.sensorapp.spirometry.analysis.SessionEvaluation
import com.bluewinglabs.sensorapp.spirometry.analysis.SessionEvaluator
import com.bluewinglabs.sensorapp.spirometry.analysis.SignalProcessing
import com.bluewinglabs.sensorapp.spirometry.analysis.SpiroMetrics
import com.bluewinglabs.sensorapp.spirometry.analysis.feedbackDe
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.store.AttemptMeta
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import com.bluewinglabs.sensorapp.spirometry.store.boxTauS
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Conducts a full §5 session above per-attempt machines. Sample-driven like the machine.
 * Hands-free after [confirmPreparation]: box check, attempts, spoken feedback, auto-advance
 * and the closing announcement all run off samples; no further tap is needed.
 */
class GuidedSessionConductor(
    private val store: SpirometrySessionStore,
    private val policy: PromptPolicy,
    private val nowEpochMs: () -> Long,
    private val sensorSource: String,
    private val deviceModel: String,
    private val appVersion: String,
    private var referencePeakHpa: Double? = null,
    private val onReferencePeak: (Double) -> Unit = {},
    private val calibration: CalibrationSetting? = null,
) {
    data class AttemptOutcome(val index: Int, val metrics: SpiroMetrics?, val quality: AttemptQuality?)

    sealed interface SessionPhase {
        data object Preparation : SessionPhase
        data class BoxCheck(val phase: BoxCheckMachine.Phase, val instructionDe: String) : SessionPhase

        /** After the box check: mouth off the mouthpiece, box back at ambient before attempt 0. */
        data class BoxRelease(val instructionDe: String) : SessionPhase
        data class InAttempt(
            val attemptIndex: Int,
            val phase: GuidedAttemptMachine.Phase,
            val instructionDe: String,
        ) : SessionPhase
        data class Feedback(
            val attemptIndex: Int,
            val metrics: SpiroMetrics?,
            val quality: AttemptQuality?,
            val feedbackDe: List<String>,
            val evaluation: SessionEvaluation,
            val autoAdvanceInS: Int,
        ) : SessionPhase
        data class Pause(val remainingS: Int) : SessionPhase
        data class Complete(val evaluation: SessionEvaluation, val outcomes: List<AttemptOutcome>) : SessionPhase
        data class Stopped(val messageDe: String, val outcomes: List<AttemptOutcome>) : SessionPhase
    }

    var phase: SessionPhase = SessionPhase.Preparation
        private set
    var sessionId: String? = null
        private set

    /** Vent time constant from this session's box check, else the default. */
    var boxTauS: Double = DEFAULT_BOX_TAU_S
        private set

    private val kLPerHpaS = calibration?.kLPerHpaS ?: DEFAULT_K_L_PER_HPA_S
    private var boxCheck: BoxCheckMachine? = null

    // Events raised outside a sample step (phase changes, finishAttempt, taps) are
    // delivered with the next onSample return so they always reach the prompt player.
    private val pending = mutableListOf<PromptEvent>()
    private var closingAnnounced = false
    private var feedbackStartNs = -1L
    private var interrupted = false
    private var releaseBaselineHpa = 0.0
    private var releaseStartNs = -1L
    private var releaseSettleStartNs = -1L
    private var releaseSpokenNs = -1L
    private var releaseText = ""
    private val spoken = mutableSetOf<String>()

    private var machine: GuidedAttemptMachine? = null
    private val outcomes = mutableListOf<AttemptOutcome>()
    private var sessionBestPeakHpa = 0.0

    // Recreated per pause so it always uses the current reference peak (a stale
    // low fallback threshold would let normal breathing falsely stop the session).
    private var pauseAbortGesture: StartGestureDetector? = null
    private var pauseStartNs = -1L
    private var pauseAnnounced = false

    fun confirmPreparation() {
        if (phase !is SessionPhase.Preparation) return
        sessionId = store.startSession(nowEpochMs()).id
        val bc = BoxCheckMachine(referencePeakHpa)
        boxCheck = bc
        phase = SessionPhase.BoxCheck(bc.phase, bc.instructionDe)
        pending += PromptEvent.Say(GuidedPromptsDe.ZEROING)
    }

    private fun startAttempt() {
        machine = GuidedAttemptMachine(policy, referencePeakHpa, boxTauS, attemptTag = "attempt-${outcomes.size}")
        phase = SessionPhase.InAttempt(outcomes.size, GuidedAttemptMachine.Phase.Prepare(0.0), GuidedPromptsDe.PREPARE)
    }

    /** The platform finished speaking (or dropped) the announcement with this [id]. */
    fun onSpeechFinished(id: String) {
        spoken += id
        machine?.onSpeechFinished(id)
    }

    fun onSample(s: SpiroSample): List<PromptEvent> {
        if (interrupted) return emptyList()
        val events = drainPending()
        when (phase) {
            is SessionPhase.BoxCheck -> events += stepBoxCheck(s)
            is SessionPhase.BoxRelease -> stepRelease(s)
            is SessionPhase.InAttempt -> {
                val m = machine ?: return events
                events += m.onSample(s)
                when (m.phase) {
                    GuidedAttemptMachine.Phase.Done, GuidedAttemptMachine.Phase.Aborted ->
                        phase = finishAttempt(m.result ?: m.snapshotResult())
                    else -> phase = SessionPhase.InAttempt(outcomes.size, m.phase, m.instructionDe)
                }
            }
            is SessionPhase.Feedback -> stepFeedback(s)
            is SessionPhase.Pause -> events += stepPause(s)
            else -> Unit
        }
        events += drainPending()
        return events
    }

    private fun drainPending(): MutableList<PromptEvent> = pending.toMutableList().also { pending.clear() }

    private fun stepBoxCheck(s: SpiroSample): List<PromptEvent> {
        val bc = boxCheck ?: return emptyList()
        val events = bc.onSample(s)
        val result = bc.result
        if (bc.phase != BoxCheckMachine.Phase.Done || result == null) {
            phase = SessionPhase.BoxCheck(bc.phase, bc.instructionDe)
            return events
        }
        sessionId?.let { store.saveBoxCheck(it, result.samples, result.meta) }
        boxTauS = result.meta.boxTauS()
        boxCheck = null
        // The verdict and the release instruction go out as ONE utterance: separate
        // interrupting Says would flush each other in the player.
        val verdicts = setOf(
            GuidedPromptsDe.BOX_CHECK_OK,
            GuidedPromptsDe.BOX_CHECK_BLOCKED,
            GuidedPromptsDe.BOX_CHECK_FAILED,
        )
        val verdict = events.firstOrNull { it is PromptEvent.Say && it.textDe in verdicts } as PromptEvent.Say?
        val text = listOfNotNull(verdict?.textDe, GuidedPromptsDe.BOX_CHECK_RELEASE).joinToString(" ")
        releaseBaselineHpa = result.meta.baselineHpa
        releaseStartNs = s.timestampNs
        releaseSettleStartNs = -1L
        releaseSpokenNs = -1L
        releaseText = text
        phase = SessionPhase.BoxRelease(GuidedPromptsDe.BOX_CHECK_RELEASE)
        return events.filterNot { it == verdict } + PromptEvent.Say(text, id = RELEASE_SPEECH_ID)
    }

    /**
     * After the announcement (verdict + "Mund weg"), wait until the box is back at the
     * box-check baseline, or give up after a timeout (never trap the user in the box).
     */
    private fun stepRelease(s: SpiroSample) {
        if (releaseSpokenNs < 0) {
            val done = RELEASE_SPEECH_ID in spoken ||
                (s.timestampNs - releaseStartNs) / 1e9 >= GuidedTuning.speechFallbackS(releaseText)
            if (!done) return
            releaseSpokenNs = s.timestampNs
        }
        val tol = GuidedTuning.ZERO_TOLERANCE_FRACTION * (referencePeakHpa ?: GuidedTuning.REF_PEAK_FALLBACK_HPA)
        if (abs(s.pressureHpa - releaseBaselineHpa) < tol) {
            if (releaseSettleStartNs < 0) releaseSettleStartNs = s.timestampNs
        } else {
            releaseSettleStartNs = -1L
        }
        val settled = releaseSettleStartNs >= 0 &&
            (s.timestampNs - releaseSettleStartNs) / 1e9 >= GuidedTuning.BOX_RELEASE_SETTLE_S
        if (settled || (s.timestampNs - releaseSpokenNs) / 1e9 >= GuidedTuning.BOX_RELEASE_TIMEOUT_S) {
            startAttempt()
        }
    }

    private fun stepFeedback(s: SpiroSample) {
        if (feedbackStartNs < 0) feedbackStartNs = s.timestampNs
        val elapsedS = (s.timestampNs - feedbackStartNs) / 1e9
        if (elapsedS >= GuidedTuning.FEEDBACK_ADVANCE_S) {
            confirmFeedback()
        } else {
            val fb = phase as SessionPhase.Feedback
            val remaining = ceil(GuidedTuning.FEEDBACK_ADVANCE_S - elapsedS).toInt()
            if (remaining != fb.autoAdvanceInS) phase = fb.copy(autoAdvanceInS = remaining)
        }
    }

    private fun finishAttempt(r: AttemptResult): SessionPhase {
        val sid = checkNotNull(sessionId) { "session is created in confirmPreparation" }
        val index = outcomes.size
        store.appendAttempt(
            sid,
            r.samples,
            AttemptMeta(
                index = index,
                startedAtEpochMs = nowEpochMs(),
                sensorSource = sensorSource,
                deviceModel = deviceModel,
                appVersion = appVersion,
                analysisVersion = SPIRO_ANALYSIS_VERSION,
                calibrationId = calibration?.id,
                calibrationLPerHpaS = kLPerHpaS,
                baselinePressureHpa = r.zeroBaselineHpa,
                guided = true,
                exhaleStartNs = r.exhaleStartNs,
                exhaleEndNs = r.exhaleEndNs,
                forcedInhaleStartNs = r.forcedInhaleStartNs,
                forcedInhaleEndNs = r.forcedInhaleEndNs,
                boxTauS = boxTauS,
            ),
        )
        // No detected exhale window (P5 timeout, external abort) -> the manoeuvre never
        // happened; do NOT analyze unbounded, or the start-gesture blow masquerades as a
        // tiny manoeuvre and phantom metrics reach the SessionEvaluator.
        val window = GuidedAnalysis.exhaleWindowS(r.samples, r.exhaleStartNs, r.exhaleEndNs)
        val analyzed = if (window == null) {
            null
        } else {
            runCatching {
                val series = SignalProcessing.toSeries(
                    r.samples,
                    r.zeroBaselineHpa,
                    kLPerHpaS = kLPerHpaS,
                    boxTauS = boxTauS,
                )
                ManoeuvreAnalyzer.analyze(series, window)?.let { m ->
                    m to QualityChecker.check(series, m, sessionBestPef(), skipLeakCheck = true)
                }
            }.getOrNull()
        }
        outcomes += AttemptOutcome(index, analyzed?.first, analyzed?.second)
        if (analyzed?.second?.acceptable == true) {
            // Report the session's running best peak so the platform stores it; the callback is
            // independent of injected cross-session reference, so the first acceptable attempt always fires.
            if (r.peakOverpressureHpa > sessionBestPeakHpa) {
                sessionBestPeakHpa = r.peakOverpressureHpa
                onReferencePeak(r.peakOverpressureHpa)
                referencePeakHpa = maxOf(referencePeakHpa ?: 0.0, r.peakOverpressureHpa)
            }
        }
        val eval = evaluate()
        store.session(sid)?.let {
            store.updateSession(
                it.copy(
                    bestAttemptIndex = eval.bestAttemptIndex,
                    acceptedCount = outcomes.count { o -> o.quality?.acceptable == true },
                ),
            )
        }
        val quality = analyzed?.second
        val feedback = quality?.issues?.map { feedbackDe(it) } ?: listOf(GuidedPromptsDe.UNANALYZABLE)
        val acceptable = quality?.acceptable == true
        pending += PromptEvent.Say(
            GuidedPromptsDe.attemptResult(
                index,
                acceptable,
                if (acceptable) null else feedback.firstOrNull() ?: GuidedPromptsDe.UNANALYZABLE,
            ),
        )
        feedbackStartNs = -1L
        return SessionPhase.Feedback(
            attemptIndex = index,
            metrics = analyzed?.first,
            quality = quality,
            feedbackDe = feedback,
            evaluation = eval,
            autoAdvanceInS = ceil(GuidedTuning.FEEDBACK_ADVANCE_S).toInt(),
        )
    }

    private fun sessionBestPef(): Double? = outcomes.mapNotNull { it.metrics?.pefLs }.maxOrNull()

    private fun evaluate(): SessionEvaluation {
        val analyzable = outcomes.filter { it.metrics != null && it.quality != null }
        val eval = SessionEvaluator.evaluate(analyzable.map { it.metrics!! to it.quality!! })
        // Evaluator indexes its input list; remap to real attempt indices before anyone persists or displays it.
        // Note: SessionEvaluator's attemptLimitReached sees only analyzable attempts;
        // the conductor enforces the §5 cap on TOTAL attempts itself (Task 10).
        return eval.copy(bestAttemptIndex = eval.bestAttemptIndex?.let { analyzable[it].index })
    }

    fun confirmFeedback() {
        if (phase !is SessionPhase.Feedback) return
        val eval = evaluate()
        when {
            eval.complete -> close(SessionPhase.Complete(eval, outcomes.toList()))
            outcomes.size >= SessionEvaluator.MAX_ATTEMPTS ->
                close(SessionPhase.Stopped(GuidedPromptsDe.STOP_LIMIT, outcomes.toList()))
            else -> {
                pauseStartNs = -1L
                pauseAnnounced = false
                pauseAbortGesture = StartGestureDetector(
                    GuidedTuning.GESTURE_FRACTION *
                        (referencePeakHpa ?: GuidedTuning.REF_PEAK_FALLBACK_HPA),
                )
                phase = SessionPhase.Pause(SessionEvaluator.MIN_PAUSE_S)
            }
        }
    }

    /** Enters a terminal phase and queues the closing announcement exactly once per session. */
    private fun close(end: SessionPhase) {
        phase = end
        if (closingAnnounced) return
        closingAnnounced = true
        // One utterance: two interrupting Says would let SESSION_DONE flush the reason.
        val text = if (end is SessionPhase.Stopped) {
            "${end.messageDe} ${GuidedPromptsDe.SESSION_DONE}"
        } else {
            GuidedPromptsDe.SESSION_DONE
        }
        pending += PromptEvent.Say(text)
    }

    /**
     * External interruption (call, app to background): ends the session. A running attempt
     * is persisted first; an unfinished box check is not saved. Nothing is spoken (the app is
     * in the background) and later samples are ignored, so nothing runs on unattended.
     * No-op before the session started or after it ended.
     */
    fun abortAttempt() {
        when (phase) {
            is SessionPhase.InAttempt -> machine?.let { m -> finishAttempt(m.result ?: m.snapshotResult()) }
            is SessionPhase.BoxCheck, is SessionPhase.BoxRelease,
            is SessionPhase.Feedback, is SessionPhase.Pause,
            -> Unit
            else -> return
        }
        machine = null
        boxCheck = null
        pending.clear()
        closingAnnounced = true
        interrupted = true
        phase = SessionPhase.Stopped(GuidedPromptsDe.STOP_INTERRUPTED, outcomes.toList())
    }

    private fun stepPause(s: SpiroSample): List<PromptEvent> {
        val events = mutableListOf<PromptEvent>()
        if (pauseStartNs < 0) pauseStartNs = s.timestampNs
        if (!pauseAnnounced) {
            pauseAnnounced = true
            events += PromptEvent.Say(GuidedPromptsDe.PAUSE)
        }
        if (pauseAbortGesture?.onSample(s.timestampNs, s.pressureHpa) == true) {
            close(SessionPhase.Stopped(GuidedPromptsDe.STOP_USER, outcomes.toList()))
            return events
        }
        val remaining = SessionEvaluator.MIN_PAUSE_S - ((s.timestampNs - pauseStartNs) / 1e9).toInt()
        if (remaining <= 0) startAttempt() else phase = SessionPhase.Pause(remaining)
        return events
    }

    private companion object {
        const val RELEASE_SPEECH_ID = "box-release"
    }
}
