package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.store.BoxCheckStatus
import com.bluewinglabs.sensorapp.spirometry.store.SpiroFileIo
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class FakeSpiroFileIo : SpiroFileIo {
    val files = mutableMapOf<String, String>()
    override fun writeText(relativePath: String, text: String) {
        files[relativePath] = text
    }

    override fun readText(relativePath: String): String? = files[relativePath]

    override fun list(relativeDir: String): List<String> = if (relativeDir.isEmpty()) {
        files.keys.map { it.substringBefore('/') }.distinct()
    } else {
        files.keys.filter { it.startsWith("$relativeDir/") }
            .map { it.removePrefix("$relativeDir/").substringBefore('/') }.distinct()
    }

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
        calibration: CalibrationSetting? = null,
    ) = GuidedSessionConductor(
        store = SpirometrySessionStore(io),
        policy = PromptPolicy.ContinuousCoaching,
        nowEpochMs = { 1_000L },
        sensorSource = "mock",
        deviceModel = "test",
        appVersion = "dev",
        referencePeakHpa = 10.0,
        onReferencePeak = onRefPeak,
        calibration = calibration,
    )

    /** Box check, then the user lets the box vent (pressure back at baseline) for the release step. */
    internal fun boxCheckWithRelease(tauS: Double = 8.0) = GuidedTraceBuilder().boxCheck(tauS).quiet(13.0).build()

    /** Confirms preparation and runs a box check plus release; returns the time (s) attempt 0 may start. */
    internal fun startSession(c: GuidedSessionConductor, tauS: Double = 8.0): Double {
        c.confirmPreparation()
        val trace = boxCheckWithRelease(tauS)
        feed(c, trace)
        assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
        return endOfTrace(trace) + 0.025
    }

    /**
     * Attempt that reaches MaxInhale and then times out three times (two retries) -> the
     * machine aborts by itself: no exhale window, so unanalyzable. Feeds until Feedback.
     */
    private fun runTimedOutAttempt(c: GuidedSessionConductor, t0S: Double): Double {
        val trace = GuidedTraceBuilder(t0S = t0S)
            .quiet(0.5).overpressure(2.5, 4.0).quiet(3.0).tidal(3, 0.8).quiet(0.3).quiet(60.0)
            .build()
        var lastNs = 0L
        for (sample in trace) {
            c.onSample(sample)
            lastNs = sample.timestampNs
            if (c.phase is GuidedSessionConductor.SessionPhase.Feedback) break
        }
        assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        return lastNs / 1e9 + 0.025
    }

    // Realistic box scale (field data 2026-09-29: ~10 hPa peak, k = 0.4 L/hPa),
    // so the offline analysis sees human-plausible volumes.
    internal fun happyAttemptTrace(t0S: Double = 0.0): List<SpiroSample> = GuidedTraceBuilder(t0S = t0S)
        .quiet(0.5).overpressure(2.5, 4.0).quiet(3.0)
        .tidal(3, 0.8).quiet(0.3).inhale(1.5).forcedExhale(kLPerHpa = 0.4).quiet(6.0)
        .build()

    private fun endOfTrace(trace: List<SpiroSample>) = trace.last().timestampNs / 1e9

    internal fun feed(c: GuidedSessionConductor, trace: List<SpiroSample>) = trace.flatMap { c.onSample(it) }

    @Test
    fun preparationIgnoresSamplesUntilConfirmed() {
        val c = conductor()
        feed(c, happyAttemptTrace())
        assertIs<GuidedSessionConductor.SessionPhase.Preparation>(c.phase)
        startSession(c)
    }

    @Test
    fun completedAttemptIsPersistedAnalyzedAndFedBack() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        val t0 = startSession(c)
        feed(c, happyAttemptTrace(t0))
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
        val c = conductor(onRefPeak = {
            lastReported = it
            reportCount++
        })
        val t0 = startSession(c)
        feed(c, happyAttemptTrace(t0))
        assertTrue(lastReported > 8.0, "peak ~10 hPa should be reported, got $lastReported")
        assertEquals(1, reportCount, "first acceptable attempt fires once")
    }

    // ── Task 10 tests ──────────────────────────────────────────────────────────

    private fun runAttempt(c: GuidedSessionConductor, t0S: Double): Double {
        val trace = happyAttemptTrace(t0S)
        feed(c, trace)
        return endOfTrace(trace)
    }

    @Test
    fun threeReproducibleAttemptsCompleteTheSession() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        var t = runAttempt(c, startSession(c))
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
        var t = startSession(c)
        repeat(8) {
            // Timed-out attempts (no exhale window) still count toward the cap.
            t = runTimedOutAttempt(c, t)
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
        // Tap-raised closing announcement arrives with the next sample, as one utterance.
        val events = feed(c, GuidedTraceBuilder(t0S = t).quiet(1.0).build())
        assertEquals(
            listOf(PromptEvent.Say("${GuidedPromptsDe.STOP_LIMIT} ${GuidedPromptsDe.SESSION_DONE}")),
            events,
        )
    }

    @Test
    fun pauseAnnouncesOnceAndCountsDown() {
        val c = conductor()
        val t = runAttempt(c, startSession(c))
        c.confirmFeedback()
        val events = feed(c, GuidedTraceBuilder(t0S = t + 0.1).quiet(5.0).build())
        assertEquals(1, events.count { it == PromptEvent.Say(GuidedPromptsDe.PAUSE) })
        val pause = assertIs<GuidedSessionConductor.SessionPhase.Pause>(c.phase)
        assertTrue(pause.remainingS in 24..26, "expected ~25 s left, got ${pause.remainingS}")
    }

    @Test
    fun abortGestureDuringPauseStopsSession() {
        val c = conductor()
        val t = runAttempt(c, startSession(c))
        c.confirmFeedback()
        feed(c, GuidedTraceBuilder(t0S = t + 0.1).quiet(2.0).overpressure(2.5, 4.0).build())
        val stopped = assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
        assertEquals(GuidedPromptsDe.STOP_USER, stopped.messageDe)
    }

    @Test
    fun bestAttemptIndexMapsToRealIndexPastUnanalyzableAttempts() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        val tStart = startSession(c)
        // Attempt 0: timed out without an exhale window, so unanalyzable.
        val tEnd0 = runTimedOutAttempt(c, tStart)
        assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase).also { fb ->
            assertEquals(null, fb.metrics, "attempt 0 must be unanalyzable")
        }
        c.confirmFeedback()
        assertIs<GuidedSessionConductor.SessionPhase.Pause>(c.phase)
        // 31 s of quiet to advance past the mandatory pause.
        val pauseTrace = GuidedTraceBuilder(t0S = tEnd0).quiet(31.0).build()
        feed(c, pauseTrace)
        assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
        // Attempt 1: happy path — analyzable and acceptable.
        val t1 = pauseTrace.last().timestampNs / 1e9
        val happyTrace = happyAttemptTrace(t0S = t1 + 0.1)
        feed(c, happyTrace)
        val fb = assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        assertNotNull(fb.metrics, "attempt 1 must analyze")
        // The evaluation's bestAttemptIndex must be 1 (real attempt index), not 0.
        assertEquals(
            1,
            fb.evaluation.bestAttemptIndex,
            "bestAttemptIndex should be 1 (real index), not 0 (evaluator-input index)",
        )
        // The session store must carry the same value.
        val sid = assertNotNull(c.sessionId)
        val sessionJson = assertNotNull(io.files["$sid/session.json"])
        assertTrue(
            "\"bestAttemptIndex\":1" in sessionJson.replace(" ", ""),
            "session.json should record bestAttemptIndex=1, got: $sessionJson",
        )
    }

    @Test
    fun externalAbortPersistsPartialAttemptAndStops() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        val tStart = startSession(c)
        // Interrupt mid-tidal: partial data only.
        feed(c, GuidedTraceBuilder(t0S = tStart).quiet(0.5).overpressure(2.5, 4.0).quiet(3.0).tidal(1, 0.8).build())
        c.abortAttempt()
        val stopped = assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
        assertEquals(GuidedPromptsDe.STOP_INTERRUPTED, stopped.messageDe)
        assertNull(stopped.outcomes.single().metrics)
        val sid = assertNotNull(c.sessionId)
        assertTrue(io.files.containsKey("$sid/attempt-0.csv"), "partial attempt must be persisted")
    }

    // ── Hands-free (box check, spoken feedback, auto-advance, closing) ──────────

    private fun store(io: FakeSpiroFileIo) = SpirometrySessionStore(io)

    @Test
    fun preparationStartsBoxCheckAndCreatesSession() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        assertIs<GuidedSessionConductor.SessionPhase.BoxCheck>(c.phase)
        assertEquals(1, store(io).sessions().size)
        assertNotNull(c.sessionId)
        val first = c.onSample(SpiroSample(0L, 1000.0))
        assertTrue(PromptEvent.Say(GuidedPromptsDe.ZEROING) in first, "zeroing must be announced")
    }

    @Test
    fun boxCheckResultIsPersistedAndAttemptStarts() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        val events = feed(c, boxCheckWithRelease(tauS = 8.0))
        val sid = assertNotNull(c.sessionId)
        val box = assertNotNull(store(io).session(sid)?.boxCheck)
        assertEquals(BoxCheckStatus.Ok, box.status)
        assertTrue(io.files.containsKey("$sid/boxcheck.csv"))
        assertNotNull(c.leakTauS)
        // Verdict and release instruction as one utterance; no standalone verdict Say.
        val release = PromptEvent.Say("${GuidedPromptsDe.BOX_CHECK_OK} ${GuidedPromptsDe.BOX_CHECK_RELEASE}")
        assertEquals(1, events.count { it == release })
        assertTrue(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_OK) !in events)
        val p = assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
        assertEquals(0, p.attemptIndex)
        assertIs<GuidedAttemptMachine.Phase.Ready>(p.phase)
    }

    @Test
    fun noBlowBoxCheckStillStartsAttempt() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        val events = feed(c, GuidedTraceBuilder().quiet(40.0).build())
        val sid = assertNotNull(c.sessionId)
        assertEquals(BoxCheckStatus.NoBlow, store(io).session(sid)?.boxCheck?.status)
        val announced = "${GuidedPromptsDe.BOX_CHECK_FAILED} ${GuidedPromptsDe.BOX_CHECK_RELEASE}"
        assertTrue(PromptEvent.Say(announced) in events, "timeout must be announced")
        assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
        assertNull(c.leakTauS)
    }

    @Test
    fun feedbackIsSpokenAndAutoAdvances() {
        val c = conductor()
        val trace = happyAttemptTrace(startSession(c))
        val events = feed(c, trace)
        assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        assertTrue(
            events.any { it is PromptEvent.Say && it.textDe.startsWith("Versuch 1 ") },
            "attempt result must be spoken, got $events",
        )
        feed(c, GuidedTraceBuilder(t0S = endOfTrace(trace) + 0.025).quiet(8.2).build())
        assertIs<GuidedSessionConductor.SessionPhase.Pause>(c.phase)
    }

    @Test
    fun attemptResultTexts() {
        assertEquals("Versuch 2 akzeptabel.", GuidedPromptsDe.attemptResult(1, true, null))
        assertEquals("Versuch 1 verworfen: Grund", GuidedPromptsDe.attemptResult(0, false, "Grund"))
    }

    @Test
    fun acceptedCountIsPersisted() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        val t0 = startSession(c)
        feed(c, happyAttemptTrace(t0))
        val fb = assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        assertEquals(true, fb.quality?.acceptable)
        assertEquals(1, store(io).session(assertNotNull(c.sessionId))?.acceptedCount)
    }

    @Test
    fun closingAnnouncementOnce() {
        val c = conductor()
        val t = runAttempt(c, startSession(c))
        c.confirmFeedback()
        val abortGesture = GuidedTraceBuilder(t0S = t + 0.1).quiet(2.0).overpressure(2.5, 4.0).build()
        val events = feed(c, abortGesture).toMutableList()
        assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
        events += feed(c, GuidedTraceBuilder(t0S = t + 5.0).quiet(5.0).build())
        val closing = events.filter { it is PromptEvent.Say && GuidedPromptsDe.SESSION_DONE in it.textDe }
        assertEquals(listOf(PromptEvent.Say("${GuidedPromptsDe.STOP_USER} ${GuidedPromptsDe.SESSION_DONE}")), closing)
        assertTrue(PromptEvent.Say(GuidedPromptsDe.STOP_USER) !in events, "reason must not be a separate Say")
    }

    @Test
    fun abortDuringBoxCheckStopsSession() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        feed(c, GuidedTraceBuilder().quiet(1.0).build())
        assertIs<GuidedSessionConductor.SessionPhase.BoxCheck>(c.phase)
        c.abortAttempt()
        val stopped = assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
        assertEquals(GuidedPromptsDe.STOP_INTERRUPTED, stopped.messageDe)
        val sid = assertNotNull(c.sessionId)
        assertNull(store(io).session(sid)?.boxCheck)
        assertTrue(io.files.keys.none { "attempt-" in it || "boxcheck" in it })
        // Later samples do nothing (the box-check trace would otherwise finish it).
        assertTrue(feed(c, GuidedTraceBuilder(t0S = 1.1).boxCheck().build()).isEmpty())
        assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
        assertNull(store(io).session(sid)?.boxCheck)
    }

    @Test
    fun abortDuringFeedbackStopsWithoutAutoAdvance() {
        val c = conductor()
        val t = runAttempt(c, startSession(c))
        assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        c.abortAttempt()
        val stopped = assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
        assertEquals(GuidedPromptsDe.STOP_INTERRUPTED, stopped.messageDe)
        assertEquals(1, stopped.outcomes.size)
        // 40 s of samples: no auto-advance, no pause, no next attempt, nothing spoken.
        val events = feed(c, GuidedTraceBuilder(t0S = t + 0.1).quiet(40.0).build())
        assertTrue(events.isEmpty(), "interrupted session must stay silent, got $events")
        assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
    }

    @Test
    fun releaseWaitsForMinimumAndSettledPressure() {
        val c = conductor()
        c.confirmPreparation()
        val box = GuidedTraceBuilder().boxCheck().build()
        feed(c, box)
        assertIs<GuidedSessionConductor.SessionPhase.BoxRelease>(c.phase)
        // Pressure is back at baseline right away, but the release lasts at least BOX_RELEASE_MIN_S.
        feed(c, GuidedTraceBuilder(t0S = endOfTrace(box) + 0.025).quiet(3.0).build())
        assertIs<GuidedSessionConductor.SessionPhase.BoxRelease>(c.phase)
        // Still inside the minimum although pressure has long settled.
        feed(c, GuidedTraceBuilder(t0S = endOfTrace(box) + 3.025).quiet(6.0).build())
        assertIs<GuidedSessionConductor.SessionPhase.BoxRelease>(c.phase)
        feed(c, GuidedTraceBuilder(t0S = endOfTrace(box) + 9.025).quiet(4.0).build())
        val p = assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
        assertEquals(0, p.attemptIndex)
    }

    @Test
    fun unsettledBoxStillStartsAttemptAfterReleaseTimeout() {
        val c = conductor()
        c.confirmPreparation()
        val box = GuidedTraceBuilder().boxCheck().build()
        feed(c, box)
        assertIs<GuidedSessionConductor.SessionPhase.BoxRelease>(c.phase)
        val t = endOfTrace(box) + 0.025
        // Box never vents: residual overpressure stays well outside the zero tolerance.
        feed(c, GuidedTraceBuilder(t0S = t).overpressure(12.0, 2.0).build())
        assertIs<GuidedSessionConductor.SessionPhase.BoxRelease>(c.phase)
        feed(c, GuidedTraceBuilder(t0S = t + 12.0).overpressure(4.0, 2.0).build())
        assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
    }

    @Test
    fun calibrationSettingIsStored() {
        val io = FakeSpiroFileIo()
        val c = conductor(io, calibration = CalibrationSetting("pump-1", 0.3))
        val t0 = startSession(c)
        feed(c, happyAttemptTrace(t0))
        assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        val meta = assertNotNull(store(io).attemptMeta(assertNotNull(c.sessionId), 0))
        assertEquals("pump-1", meta.calibrationId)
        assertEquals(0.3, meta.calibrationLPerHpa)
    }
}
