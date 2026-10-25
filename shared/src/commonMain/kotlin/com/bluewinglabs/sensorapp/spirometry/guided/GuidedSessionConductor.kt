package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.AttemptQuality
import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_K_L_PER_HPA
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

/** Conducts a full §5 session above per-attempt machines. Sample-driven like the machine. */
class GuidedSessionConductor(
    private val store: SpirometrySessionStore,
    private val policy: PromptPolicy,
    private val nowEpochMs: () -> Long,
    private val sensorSource: String,
    private val deviceModel: String,
    private val appVersion: String,
    private var referencePeakHpa: Double? = null,
    private val onReferencePeak: (Double) -> Unit = {},
) {
    data class AttemptOutcome(val index: Int, val metrics: SpiroMetrics?, val quality: AttemptQuality?)

    sealed interface SessionPhase {
        data object Preparation : SessionPhase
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
        ) : SessionPhase
        data class Pause(val remainingS: Int) : SessionPhase
        data class Complete(val evaluation: SessionEvaluation, val outcomes: List<AttemptOutcome>) : SessionPhase
        data class Stopped(val messageDe: String, val outcomes: List<AttemptOutcome>) : SessionPhase
    }

    var phase: SessionPhase = SessionPhase.Preparation
        private set
    var sessionId: String? = null
        private set

    private var machine: GuidedAttemptMachine? = null
    private val outcomes = mutableListOf<AttemptOutcome>()
    private var sessionBestPeakHpa = 0.0

    // Recreated per pause so it always uses the current reference peak (a stale
    // low fallback threshold would let normal breathing falsely stop the session).
    private var pauseAbortGesture: StartGestureDetector? = null
    private var pauseStartNs = -1L
    private var pauseAnnounced = false

    fun confirmPreparation() {
        if (phase is SessionPhase.Preparation) startAttempt()
    }

    private fun startAttempt() {
        machine = GuidedAttemptMachine(policy, referencePeakHpa)
        phase = SessionPhase.InAttempt(outcomes.size, GuidedAttemptMachine.Phase.Ready(0.0), GuidedPromptsDe.READY)
    }

    fun onSample(s: SpiroSample): List<PromptEvent> = when (phase) {
        is SessionPhase.InAttempt -> {
            val m = machine ?: return emptyList()
            val events = m.onSample(s)
            when (m.phase) {
                GuidedAttemptMachine.Phase.Done, GuidedAttemptMachine.Phase.Aborted ->
                    phase = finishAttempt(m.result ?: m.snapshotResult())
                else -> phase = SessionPhase.InAttempt(outcomes.size, m.phase, m.instructionDe)
            }
            events
        }
        is SessionPhase.Pause -> stepPause(s)
        else -> emptyList()
    }

    private fun finishAttempt(r: AttemptResult): SessionPhase {
        val sid = sessionId ?: store.startSession(nowEpochMs()).id.also { sessionId = it }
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
                calibrationLPerHpa = DEFAULT_K_L_PER_HPA,
                baselinePressureHpa = r.zeroBaselineHpa,
                guided = true,
                exhaleStartNs = r.exhaleStartNs,
                exhaleEndNs = r.exhaleEndNs,
                forcedInhaleStartNs = r.forcedInhaleStartNs,
                forcedInhaleEndNs = r.forcedInhaleEndNs,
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
                val series = SignalProcessing.toSeries(r.samples, r.zeroBaselineHpa)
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
        sessionId?.let { id ->
            store.session(id)?.let { store.updateSession(it.copy(bestAttemptIndex = eval.bestAttemptIndex)) }
        }
        return SessionPhase.Feedback(
            attemptIndex = index,
            metrics = analyzed?.first,
            quality = analyzed?.second,
            feedbackDe = analyzed?.second?.issues?.map { feedbackDe(it) }
                ?.ifEmpty { emptyList() }
                ?: listOf(GuidedPromptsDe.UNANALYZABLE),
            evaluation = eval,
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
        phase = when {
            eval.complete -> SessionPhase.Complete(eval, outcomes.toList())
            outcomes.size >= SessionEvaluator.MAX_ATTEMPTS ->
                SessionPhase.Stopped(GuidedPromptsDe.STOP_LIMIT, outcomes.toList())
            else -> {
                pauseStartNs = -1L
                pauseAnnounced = false
                pauseAbortGesture = StartGestureDetector(
                    GuidedTuning.GESTURE_FRACTION *
                        (referencePeakHpa ?: GuidedTuning.REF_PEAK_FALLBACK_HPA),
                )
                SessionPhase.Pause(SessionEvaluator.MIN_PAUSE_S)
            }
        }
    }

    /** External interruption (call, onStop): persist what we have, land in Feedback. */
    fun abortAttempt() {
        val m = machine ?: return
        if (phase !is SessionPhase.InAttempt) return
        phase = finishAttempt(m.result ?: m.snapshotResult())
        machine = null
    }

    private fun stepPause(s: SpiroSample): List<PromptEvent> {
        val events = mutableListOf<PromptEvent>()
        if (pauseStartNs < 0) pauseStartNs = s.timestampNs
        if (!pauseAnnounced) {
            pauseAnnounced = true
            events += PromptEvent.Say(GuidedPromptsDe.PAUSE)
        }
        if (pauseAbortGesture?.onSample(s.timestampNs, s.pressureHpa) == true) {
            phase = SessionPhase.Stopped(GuidedPromptsDe.STOP_USER, outcomes.toList())
            return events
        }
        val remaining = SessionEvaluator.MIN_PAUSE_S - ((s.timestampNs - pauseStartNs) / 1e9).toInt()
        if (remaining <= 0) startAttempt() else phase = SessionPhase.Pause(remaining)
        return events
    }
}
