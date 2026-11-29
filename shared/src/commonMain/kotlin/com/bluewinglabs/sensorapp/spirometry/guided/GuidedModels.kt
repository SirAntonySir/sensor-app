package com.bluewinglabs.sensorapp.spirometry.guided

enum class PromptPolicy { ContinuousCoaching, PausesOnly }
enum class ToneKind { Countdown, Start, Confirm, Encourage }
enum class HapticKind { Confirm }

/** Emitted by the machine as data; platforms render (TTS / ToneGenerator / Vibrator). */
sealed interface PromptEvent {
    /**
     * [interrupt] = false marks a repeat/encouragement that must NOT cut off
     * a currently spoken announcement — the player drops it while speaking.
     * Phase announcements keep the default and interrupt whatever runs.
     * [id] marks an announcement the flow waits for: the platform reports it back via
     * `onSpeechFinished(id)` once it has been spoken (or dropped).
     */
    data class Say(val textDe: String, val interrupt: Boolean = true, val id: String? = null) : PromptEvent
    data class Tone(val kind: ToneKind) : PromptEvent
    data class Haptic(val kind: HapticKind) : PromptEvent
}

/**
 * All user-facing German strings of the guided flow. The instruction texts
 * were field-revised on 2026-09-29 (first real box session): the terse §3
 * announcements confused the user mid-manoeuvre. They deliberately supersede
 * the spec's verbatim wording — the spec text is to be updated to match.
 */
object GuidedPromptsDe {
    const val PREPARATION =
        "Aufrecht hinsetzen, Box schließen. Durch das Mundstück nur pusten und kräftig einatmen, " +
            "sonst den Mund weglassen. Beim forcierten Manöver kann Schwindel auftreten."
    const val BOX_CLOSE = "Box jetzt schließen. Der Box-Check beginnt gleich."
    const val ZEROING = "Kurz die Luft anhalten — zwei Sekunden Nullabgleich."

    // Open-circuit manoeuvre (field 2026-11-29): calm and deep breathing happen off the
    // mouthpiece — the closed box has no fresh air.
    const val PREPARE =
        "Mund weg vom Mundstück und ruhig durchatmen. Beim Ton tief einatmen, so voll wie möglich, " +
            "dann das Mundstück fest umschließen und so fest und lange wie möglich pusten."
    const val ARMED = "Tief einatmen, Mundstück umschließen und pusten!"
    const val EXHALE = "Pusten, so lange Luft kommt!"
    const val EXHALE_MORE = "Weiter pusten! Weiter!"
    const val FORCED_INHALE = "Und jetzt sofort kräftig einatmen!"
    const val RECOVERY = "Mund weg vom Mundstück und ruhig weiteratmen."
    const val PAUSE = "Kurze Pause — gleich geht es weiter."
    const val RETRY_INHALE = "Da kam nichts an — noch einmal: beim Ton tief einatmen und dann fest pusten!"
    const val UNANALYZABLE = "Der Versuch konnte nicht ausgewertet werden. Bitte wiederholen."
    const val STOP_LIMIT = "Maximal acht Versuche pro Sitzung erreicht — bitte für heute beenden."
    const val STOP_USER = "Sitzung abgebrochen."
    const val STOP_INTERRUPTED = "Messung unterbrochen."
    const val BOX_CHECK_BLOW = "Box-Check: gleichmäßig in das Mundstück pusten, bis der Balken voll ist."
    const val BOX_CHECK_HOLD = "Stopp — Luft anhalten, Lippen am Mundstück lassen."
    const val BOX_CHECK_OK = "Das Belüftungsloch ist frei."
    const val BOX_CHECK_BLOCKED =
        "Die Box entlüftet zu langsam — ist das Loch frei? Die Messung läuft trotzdem weiter."
    const val BOX_CHECK_FAILED = "Box-Check nicht gelungen — die Messung läuft mit Standardwerten weiter."
    const val BOX_CHECK_RELEASE = "Mund weg vom Mundstück."
    const val SESSION_DONE = "Messung beendet. Du kannst die Box jetzt öffnen."

    /** Spoken attempt verdict; [reasonDe] is the first feedback line of a rejected attempt. */
    fun attemptResult(index: Int, acceptable: Boolean, reasonDe: String?): String =
        if (acceptable) "Versuch ${index + 1} akzeptabel." else "Versuch ${index + 1} verworfen: $reasonDe"
}

/** Tuning constants — expect adjustment after the §10 box experiments. */
object GuidedTuning {
    // Until a session stores a real peak. Forced blows on the vented box peak at ~15 hPa
    // (field 2026-11-29); the old 5 hPa let 2 hPa breathing bumps start the exhale.
    const val REF_PEAK_FALLBACK_HPA = 15.0
    const val GESTURE_FRACTION = 0.25 // §4: 20–30 % of measurement pressure
    const val GESTURE_HOLD_S = 2.0 // §4: 2 s sustained overpressure
    const val GESTURE_DRAIN_PER_S = 0.5 // §4: bar drains gradually (empty in 2 s)
    const val GESTURE_EMA_TAU_S = 20.0 // slow ambient-tracking baseline
    const val LEAK_SETTLE_S = 0.3 // slow-decay fallback fit: skip this long after the plateau

    // Vent verdict (flow-meter box, field 2026-11-29: tau ~0.2 s). Above the band the vent
    // is (partly) blocked; the fit only needs to be roughly exponential.
    const val VENT_TAU_MIN_S = 0.03
    const val VENT_TAU_MAX_S = 1.0
    const val VENT_MIN_R2 = 0.8

    // Box-check hold ends once the pressure stayed below this share of the hold maximum
    // for VENT_RELEASED_S (the person released and the vent emptied the box).
    const val VENT_RELEASED_FRACTION = 0.15
    const val VENT_RELEASED_S = 0.5

    // The box check is a gentle blow (field: ~2.5 hPa), so its bar and zeroing use this fixed
    // reference rather than the session's forced-blow reference peak (~15 hPa).
    const val BOX_CHECK_REF_HPA = 5.0

    // After "Los geht's" the lid is still being closed (field 2026-11-29: ±0.35 hPa 2-3 s after
    // the tap). The box check waits at least this long and for a quiet stretch before zeroing.
    const val BOX_SETTLE_MIN_S = 5.0
    const val BOX_SETTLE_QUIET_S = 2.0
    const val BOX_SETTLE_MAX_S = 20.0 // never settles -> start the box check anyway
    const val BOX_CHECK_HOLD_MAX_S = 10.0 // cap on the hold, measured from hold start
    const val BOX_CHECK_BLOW_TIMEOUT_S = 15.0 // no start gesture by then -> box check skipped
    const val BOX_CHECK_ZERO_TIMEOUT_S = 10.0 // zeroing never settled (breathing/noise) -> box check skipped
    const val BOX_RELEASE_SETTLE_S = 1.0 // pressure back near ambient this long (after the announcement)
    const val BOX_RELEASE_TIMEOUT_S = 16.0 // after the announcement: box never settles -> start attempt 0 anyway
    const val FEEDBACK_ADVANCE_S = 8.0 // Feedback auto-advances after this much sample time
    const val ZEROING_S = 2.0 // §3 P2
    const val ZERO_TOLERANCE_FRACTION = 0.05 // "quiet" = within this fraction of refPeak

    // Open-circuit attempt (flow-meter box, v7). Flow thresholds act on the vent flow
    // q = p + tau * dp/dt (hPa), scaled by the reference peak like the old pressure ones.
    const val PREPARE_ZERO_TIMEOUT_S = 12.0 // box never quiet -> zero = average so far
    const val ARMED_WAIT_S = 20.0 // no blow after the start tone -> retry prompt
    const val FLOW_START_FRACTION = 0.10 // blow onset
    const val FLOW_CONFIRM_S = 0.1 // a flow run must last this long to count
    const val INHALE_FLOW_FRACTION = 0.10 // inhale onset (negative flow)
    const val EXHALE_END_PEAK_FRACTION = 0.03 // |q| below this share of the blow's peak q ...
    const val EXHALE_QUIET_S = 1.0 // ... for this long = flow stopped
    const val EXHALE_MAX_S = 20.0 // safety net only; the breath ends the exhale

    // The inhale through the vent takes 6-9 s and the suction then creeps back to zero over
    // seconds (field 2026-11-29). It is over once the suction stayed below this share of its
    // own peak for INHALE_SETTLE_S (inhale stopped or mouth off).
    const val INHALE_END_PEAK_FRACTION = 0.2
    const val INHALE_SETTLE_S = 0.3
    const val FORCED_INHALE_WAIT_S = 20.0 // the phone waits for the inhale; none by then -> Recovery
    const val FORCED_INHALE_MAX_S = 30.0 // safety net only

    // Box-check zeroing still waits this long for its announcement.
    const val INSTRUCTION_GRACE_S = 3.0

    // Timeouts repeat the step this many times before the attempt aborts.
    const val STEP_RETRY_MAX = 2
    const val ENCOURAGE_INTERVAL_S = 1.5 // §3 P5: Ansporn alle 1,5 s

    // When the platform never reports an announcement as spoken (no TTS engine), the flow
    // waits this estimate instead: generous ~12 chars/s plus a second, doubled, capped.
    const val SPEECH_FALLBACK_MAX_S = 20.0

    fun speechFallbackS(text: String): Double = minOf(SPEECH_FALLBACK_MAX_S, (text.length / 12.0 + 1.0) * 2.0)

    const val RECOVERY_S = 5.0 // §3 P6
    const val EXHALE_WINDOW_LEAD_S = 0.5 // analyzer window starts this early
    const val STALL_NOTICE_S = 1.5 // screen shows notice after this w/o samples
}
