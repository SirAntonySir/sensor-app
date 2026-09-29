package com.cloudhaus.sensorapp.spirometry.guided

enum class PromptPolicy { ContinuousCoaching, PausesOnly }
enum class ToneKind { Countdown, Start, Confirm, Encourage }
enum class HapticKind { Confirm }

/** Emitted by the machine as data; platforms render (TTS / ToneGenerator / Vibrator). */
sealed interface PromptEvent {
    data class Say(val textDe: String) : PromptEvent
    data class Tone(val kind: ToneKind) : PromptEvent
    data class Haptic(val kind: HapticKind) : PromptEvent
}

/** All user-facing German strings of the guided flow. §3 announcements verbatim. */
object GuidedPromptsDe {
    const val PREPARATION =
        "Aufrecht hinsetzen, das Mundstück fest mit den Lippen umschließen, Box schließen. " +
            "Beim forcierten Manöver kann Schwindel auftreten."
    const val READY = "Zum Starten anhaltend in das Mundstück ausatmen."
    const val ZEROING = "Ruhig bleiben — Nullabgleich läuft."
    const val TIDAL = "Atmen Sie ruhig und normal weiter."          // §3 P3, verbatim
    const val MAX_INHALE = "Jetzt so tief einatmen wie möglich."     // §3 P4, verbatim
    const val EXHALE = "Ausstoßen! Weiter! Weiter!"                  // §3 P5, verbatim
    const val EXHALE_MORE = "Weiter! Weiter!"                        // §3 P5 repeat, verbatim
    const val RECOVERY = "Sie können normal weiteratmen."            // §3 P6, verbatim
    const val PAUSE = "Kurze Pause — gleich geht es weiter."
    const val UNANALYZABLE = "Der Versuch konnte nicht ausgewertet werden. Bitte wiederholen."
    const val STOP_LIMIT = "Maximal acht Versuche pro Sitzung erreicht — bitte für heute beenden."
    const val STOP_USER = "Sitzung abgebrochen."
}

/** Tuning constants — expect adjustment after the §10 box experiments. */
object GuidedTuning {
    const val REF_PEAK_FALLBACK_HPA = 5.0     // until the first session stores a real peak
    const val GESTURE_FRACTION = 0.25         // §4: 20–30 % of measurement pressure
    const val GESTURE_HOLD_S = 2.0            // §4: 2 s sustained overpressure
    const val GESTURE_DRAIN_PER_S = 0.5       // §4: bar drains gradually (empty in 2 s)
    const val GESTURE_EMA_TAU_S = 20.0        // slow ambient-tracking baseline
    const val ZEROING_S = 2.0                 // §3 P2
    const val ZERO_TOLERANCE_FRACTION = 0.05  // "quiet" = within this fraction of refPeak
    const val TIDAL_FRACTION = 0.04           // breath-cycle detection threshold
    const val TIDAL_CYCLES = 3                // §3 P3: 3–4 Atemzüge
    const val INHALE_DROP_FRACTION = 0.10     // minimum depth below baseline to count
    const val INHALE_TOL_FRACTION = 0.02      // "still falling" tolerance
    const val INHALE_PLATEAU_S = 0.4          // §3 P4: Plateau im Signal
    const val EXHALE_START_FRACTION = 0.10    // overpressure marking exhale onset
    const val EXHALE_WAIT_TIMEOUT_S = 8.0     // P5 without any exhale -> abort
    const val INHALE_WAIT_TIMEOUT_S = 15.0   // generous — a deep inhale takes seconds; hitting this means genuinely stuck; mirrors EXHALE_WAIT_TIMEOUT_S so the user is never trapped in the box
    const val ENCOURAGE_INTERVAL_S = 1.5      // §3 P5: Ansporn alle 1,5 s
    const val EXHALE_MAX_S = 12.0             // hard cap; plateau is the normal end
    const val LIVE_MIN_EXHALE_S = 3.0         // earliest the live plateau may end the blow
    // Trailing-1s pressure gain below this share of the attempt's peak = live
    // plateau. 0.006 makes the live cut coincide with the offline 25 ml
    // plateau criterion on the synthetic full-blow profile (2.5/400), while
    // staying scale-free for real boxes whose peaks are ~40x smaller.
    const val LIVE_PLATEAU_PEAK_FRACTION = 0.006
    const val RECOVERY_S = 5.0                // §3 P6
    const val EXHALE_WINDOW_LEAD_S = 0.5      // analyzer window starts this early
    const val STALL_NOTICE_S = 1.5            // screen shows notice after this w/o samples
}
