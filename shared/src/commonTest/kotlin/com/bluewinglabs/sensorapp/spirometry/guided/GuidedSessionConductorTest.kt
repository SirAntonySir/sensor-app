package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.store.SpiroFileIo
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

internal class FakeSpiroFileIo : SpiroFileIo {
    val files = mutableMapOf<String, String>()
    override fun writeText(relativePath: String, text: String) { files[relativePath] = text }
    override fun readText(relativePath: String): String? = files[relativePath]
    override fun list(relativeDir: String): List<String> =
        if (relativeDir.isEmpty()) files.keys.map { it.substringBefore('/') }.distinct()
        else files.keys.filter { it.startsWith("$relativeDir/") }
            .map { it.removePrefix("$relativeDir/").substringBefore('/') }.distinct()
    override fun delete(relativePath: String) {
        files.keys.filter { it == relativePath || it.startsWith("$relativePath/") }
            .toList().forEach { files.remove(it) }
    }
    override fun absolutePath(relativePath: String): String = "/fake/$relativePath"
}

class GuidedSessionConductorTest {

    internal fun conductor(
        io: FakeSpiroFileIo = FakeSpiroFileIo(),
        onRefPeak: (Double) -> Unit = {},
    ) = GuidedSessionConductor(
        store = SpirometrySessionStore(io),
        policy = PromptPolicy.ContinuousCoaching,
        nowEpochMs = { 1_000L },
        sensorSource = "mock",
        deviceModel = "test",
        appVersion = "dev",
        referencePeakHpa = 10.0,
        onReferencePeak = onRefPeak,
    )

    // Realistic box scale (field data 2026-09-29: ~10 hPa peak, k = 0.4 L/hPa),
    // so the offline analysis sees human-plausible volumes.
    internal fun happyAttemptTrace(t0S: Double = 0.0): List<SpiroSample> =
        GuidedTraceBuilder(t0S = t0S)
            .quiet(0.5).overpressure(2.5, 4.0).quiet(3.0)
            .tidal(3, 0.8).quiet(0.3).inhale(1.5).forcedExhale(kLPerHpa = 0.4).quiet(6.0)
            .build()

    internal fun feed(c: GuidedSessionConductor, trace: List<SpiroSample>) =
        trace.flatMap { c.onSample(it) }

    @Test
    fun preparationIgnoresSamplesUntilConfirmed() {
        val c = conductor()
        feed(c, happyAttemptTrace())
        assertIs<GuidedSessionConductor.SessionPhase.Preparation>(c.phase)
        c.confirmPreparation()
        assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
    }

    @Test
    fun completedAttemptIsPersistedAnalyzedAndFedBack() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        feed(c, happyAttemptTrace())
        val fb = assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        assertNotNull(fb.metrics, "happy attempt must analyze")
        assertNotNull(fb.quality)
        val sid = assertNotNull(c.sessionId)
        assertTrue(io.files.containsKey("$sid/attempt-0.csv"))
        val metaJson = assertNotNull(io.files["$sid/attempt-0.meta.json"])
        assertTrue("\"guided\":true" in metaJson.replace(" ", ""))
        assertTrue("exhaleStartNs" in metaJson)
    }

    @Test
    fun referencePeakReportedForAcceptableAttempt() {
        var reportCount = 0
        var lastReported = 0.0
        val c = conductor(onRefPeak = { lastReported = it; reportCount++ })
        c.confirmPreparation()
        feed(c, happyAttemptTrace())
        assertTrue(lastReported > 8.0, "peak ~10 hPa should be reported, got $lastReported")
        assertEquals(1, reportCount, "first acceptable attempt fires once")
    }

    // ── Task 10 tests ──────────────────────────────────────────────────────────

    private fun endOfTrace(trace: List<SpiroSample>) = trace.last().timestampNs / 1e9

    private fun runAttempt(c: GuidedSessionConductor, t0S: Double): Double {
        val trace = happyAttemptTrace(t0S)
        feed(c, trace)
        return endOfTrace(trace)
    }

    @Test
    fun threeReproducibleAttemptsCompleteTheSession() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        var t = runAttempt(c, 0.0)
        repeat(2) {
            c.confirmFeedback()
            assertIs<GuidedSessionConductor.SessionPhase.Pause>(c.phase)
            // 31 s of quiet advances the pause and rolls into the next attempt.
            val pauseTrace = GuidedTraceBuilder(t0S = t + 0.1).quiet(31.0).build()
            feed(c, pauseTrace)
            assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
            t = runAttempt(c, endOfTrace(pauseTrace) + 0.1)
        }
        c.confirmFeedback()
        val done = assertIs<GuidedSessionConductor.SessionPhase.Complete>(c.phase)
        assertTrue(done.evaluation.complete)
        assertEquals(3, done.outcomes.size)
        // bestAttemptIndex persisted on the session
        val sid = assertNotNull(c.sessionId)
        assertTrue("bestAttemptIndex" in assertNotNull(io.files["$sid/session.json"]))
    }

    @Test
    fun eightAttemptsHardStopWithNotice() {
        val c = conductor()
        c.confirmPreparation()
        var t = 0.0
        repeat(8) {
            // Externally aborted attempts (no exhale window) still count toward the cap.
            // (P5/P4 timeouts no longer abort — they retry the step.)
            val trace = GuidedTraceBuilder(t0S = t)
                .quiet(0.5).overpressure(2.5, 4.0).quiet(3.0).tidal(1, 0.8).build()
            feed(c, trace)
            c.abortAttempt()
            t = endOfTrace(trace) + 0.1
            if (it < 7) {
                c.confirmFeedback()
                val pause = GuidedTraceBuilder(t0S = t).quiet(31.0).build()
                feed(c, pause)
                t = endOfTrace(pause) + 0.1
            }
        }
        c.confirmFeedback()
        val stopped = assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
        assertEquals(GuidedPromptsDe.STOP_LIMIT, stopped.messageDe)
        assertEquals(8, stopped.outcomes.size)
    }

    @Test
    fun pauseAnnouncesOnceAndCountsDown() {
        val c = conductor()
        c.confirmPreparation()
        val t = runAttempt(c, 0.0)
        c.confirmFeedback()
        val events = feed(c, GuidedTraceBuilder(t0S = t + 0.1).quiet(5.0).build())
        assertEquals(1, events.count { it == PromptEvent.Say(GuidedPromptsDe.PAUSE) })
        val pause = assertIs<GuidedSessionConductor.SessionPhase.Pause>(c.phase)
        assertTrue(pause.remainingS in 24..26, "expected ~25 s left, got ${pause.remainingS}")
    }

    @Test
    fun abortGestureDuringPauseStopsSession() {
        val c = conductor()
        c.confirmPreparation()
        val t = runAttempt(c, 0.0)
        c.confirmFeedback()
        feed(c, GuidedTraceBuilder(t0S = t + 0.1).quiet(2.0).overpressure(2.5, 4.0).build())
        val stopped = assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
        assertEquals(GuidedPromptsDe.STOP_USER, stopped.messageDe)
    }

    @Test
    fun bestAttemptIndexMapsToRealIndexPastUnanalyzableAttempts() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        // Attempt 0: externally aborted mid-tidal — no exhale window, so unanalyzable.
        val unanalyzableTrace = GuidedTraceBuilder(t0S = 0.0)
            .quiet(0.5).overpressure(2.5, 4.0).quiet(3.0).tidal(1, 0.8)
            .build()
        feed(c, unanalyzableTrace)
        c.abortAttempt()
        assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase).also { fb ->
            assertEquals(null, fb.metrics, "attempt 0 must be unanalyzable")
        }
        c.confirmFeedback()
        assertIs<GuidedSessionConductor.SessionPhase.Pause>(c.phase)
        // 31 s of quiet to advance past the mandatory pause.
        val t0 = unanalyzableTrace.last().timestampNs / 1e9
        val pauseTrace = GuidedTraceBuilder(t0S = t0 + 0.1).quiet(31.0).build()
        feed(c, pauseTrace)
        assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
        // Attempt 1: happy path — analyzable and acceptable.
        val t1 = pauseTrace.last().timestampNs / 1e9
        val happyTrace = happyAttemptTrace(t0S = t1 + 0.1)
        feed(c, happyTrace)
        val fb = assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        assertNotNull(fb.metrics, "attempt 1 must analyze")
        // The evaluation's bestAttemptIndex must be 1 (real attempt index), not 0.
        assertEquals(1, fb.evaluation.bestAttemptIndex,
            "bestAttemptIndex should be 1 (real index), not 0 (evaluator-input index)")
        // The session store must carry the same value.
        val sid = assertNotNull(c.sessionId)
        val sessionJson = assertNotNull(io.files["$sid/session.json"])
        assertTrue("\"bestAttemptIndex\":1" in sessionJson.replace(" ", ""),
            "session.json should record bestAttemptIndex=1, got: $sessionJson")
    }

    @Test
    fun externalAbortPersistsPartialAttemptAsRejected() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        // Interrupt mid-tidal: partial data only.
        feed(c, GuidedTraceBuilder().quiet(0.5).overpressure(2.5, 4.0).quiet(3.0).tidal(1, 0.8).build())
        c.abortAttempt()
        val fb = assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        assertEquals(listOf(GuidedPromptsDe.UNANALYZABLE), fb.feedbackDe)
        val sid = assertNotNull(c.sessionId)
        assertTrue(io.files.containsKey("$sid/attempt-0.csv"), "partial attempt must be persisted")
    }
}
