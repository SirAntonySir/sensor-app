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
     */
    data class Say(val textDe: String, val interrupt: Boolean = true) : PromptEvent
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
        "Aufrecht hinsetzen, das Mundstück fest mit den Lippen umschließen, Box schließen. " +
            "Beim forcierten Manöver kann Schwindel auftreten."
    const val READY = "Gleichmäßig in das Mundstück atmen, bis der Balken voll ist — das startet die Messung."
    const val ZEROING = "Kurz die Luft anhalten — zwei Sekunden Nullabgleich."
    const val TIDAL = "Einfach ruhig und normal durch das Mundstück weiteratmen."
    const val MAX_INHALE = "Jetzt durch das Mundstück so tief einatmen, wie du kannst — ganz voll machen!"
    const val EXHALE = "Jetzt so fest und schnell wie möglich in das Mundstück pusten — und weiterpusten, bis keine Luft mehr kommt!"
    const val EXHALE_MORE = "Weiter pusten! Weiter!"
    const val FORCED_INHALE = "Und jetzt sofort kräftig und tief wieder einatmen!"
    const val RECOVERY = "Sie können normal weiteratmen." // §3 P6, verbatim
    const val PAUSE = "Kurze Pause — gleich geht es weiter."
    const val RETRY_INHALE = "Da kam nichts an — noch einmal: tief einatmen und dann fest pusten!"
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
    const val BOX_CHECK_RELEASE =
        "Kurz den Mund vom Mundstück nehmen, damit die Box Luft ablässt, dann das Mundstück wieder fest umschließen."
    const val SESSION_DONE = "Messung beendet. Du kannst die Box jetzt öffnen."

    /** Spoken attempt verdict; [reasonDe] is the first feedback line of a rejected attempt. */
    fun attemptResult(index: Int, acceptable: Boolean, reasonDe: String?): String =
        if (acceptable) "Versuch ${index + 1} akzeptabel." else "Versuch ${index + 1} verworfen: $reasonDe"
}

/** Tuning constants — expect adjustment after the §10 box experiments. */
object GuidedTuning {
    const val REF_PEAK_FALLBACK_HPA = 5.0 // until the first session stores a real peak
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

    // The box check is a gentle blow (field: ~2.5 hPa), so its start gesture keeps the old
    // 5 hPa reference even after REF_PEAK_FALLBACK_HPA rose to the forced-blow scale.
    const val BOX_CHECK_REF_FALLBACK_HPA = 5.0
    const val BOX_CHECK_HOLD_MAX_S = 10.0 // cap on the hold, measured from hold start
    const val BOX_CHECK_BLOW_TIMEOUT_S = 15.0 // no start gesture by then -> box check skipped
    const val BOX_CHECK_ZERO_TIMEOUT_S = 10.0 // zeroing never settled (breathing/noise) -> box check skipped
    const val BOX_RELEASE_SETTLE_S = 1.0 // pressure back near ambient this long before attempt 0
    const val BOX_RELEASE_MIN_S = 12.0 // release step lasts at least this long (announcement + venting)
    const val BOX_RELEASE_TIMEOUT_S = 16.0 // box never settles -> start attempt 0 anyway
    const val FEEDBACK_ADVANCE_S = 8.0 // Feedback auto-advances after this much sample time
    const val ZEROING_S = 2.0 // §3 P2
    const val ZERO_TOLERANCE_FRACTION = 0.05 // "quiet" = within this fraction of refPeak
    const val TIDAL_FRACTION = 0.04 // breath-cycle detection threshold
    const val TIDAL_CYCLES = 3 // §3 P3: 3–4 Atemzüge
    const val INHALE_DROP_FRACTION = 0.10 // minimum depth below baseline to count
    const val INHALE_TOL_FRACTION = 0.02 // "still falling" tolerance
    const val INHALE_PLATEAU_S = 0.4 // §3 P4: Plateau im Signal
    const val EXHALE_START_FRACTION = 0.10 // overpressure marking exhale onset
    const val EXHALE_WAIT_TIMEOUT_S = 8.0 // P5 without any exhale -> abort

    // Generous — a deep inhale takes seconds; hitting this means genuinely stuck.
    // Mirrors EXHALE_WAIT_TIMEOUT_S so the user is never trapped in the box.
    const val INHALE_WAIT_TIMEOUT_S = 15.0

    // A phase may not exit before its announcement had time to finish, even if
    // the signal condition is already met (field feedback 2026-09-29: fast
    // transitions cut off the running instruction). Data capture is unaffected.
    const val INSTRUCTION_GRACE_S = 3.0

    // Sustained overpressure above GESTURE_FRACTION for this long during a calm
    // phase reroutes into ForcedExhale (early blow != abort; field 2026-09-29).
    const val EARLY_EXHALE_HOLD_S = 1.5

    // Timeouts repeat the step this many times before the attempt aborts.
    const val STEP_RETRY_MAX = 2
    const val ENCOURAGE_INTERVAL_S = 1.5 // §3 P5: Ansporn alle 1,5 s
    const val EXHALE_MAX_S = 12.0 // hard cap; plateau is the normal end

    // Earliest the live plateau may end the blow. §5 acceptance needs FET
    // ≥6 s and the offline timeZero sits ~0.1 s after the live start marker,
    // so the window carries a margin (field 2026-09-29: a 6.0 s window
    // yielded FET 5.89 — rejected by a technicality).
    const val LIVE_MIN_EXHALE_S = 6.5

    // Trailing-1s pressure gain below this share of the attempt's peak = live
    // plateau. 0.006 makes the live cut coincide with the offline 25 ml
    // plateau criterion on the synthetic full-blow profile (2.5/400), while
    // staying scale-free for real boxes whose peaks are ~40x smaller.
    const val LIVE_PLATEAU_PEAK_FRACTION = 0.006

    // P5b forced inhale (closes the flow-volume loop). Start = drop from the
    // end-of-exhale pressure by this share of the attempt's peak — large enough
    // that the slow box leak (E3) alone does not trigger it within the wait.
    const val FORCED_INHALE_START_FRACTION = 0.25
    const val FORCED_INHALE_WAIT_S = 4.0 // no inhale by then -> Recovery, attempt kept
    const val FORCED_INHALE_MAX_S = 6.0 // hard cap once the inhale started
    const val RECOVERY_S = 5.0 // §3 P6
    const val EXHALE_WINDOW_LEAD_S = 0.5 // analyzer window starts this early
    const val STALL_NOTICE_S = 1.5 // screen shows notice after this w/o samples
}
