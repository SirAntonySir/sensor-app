package com.bluewinglabs.sensorapp.ui.spirometry

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import com.bluewinglabs.sensorapp.spirometry.guided.HapticKind
import com.bluewinglabs.sensorapp.spirometry.guided.PromptEvent
import com.bluewinglabs.sensorapp.spirometry.guided.ToneKind
import java.util.Locale

/** Renders machine prompt events. Native German TTS per spec §4; never blocks the flow. */
class PromptPlayer(context: Context) {
    @Volatile private var ttsReady = false
    private lateinit var tts: TextToSpeech
    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.language = Locale.GERMAN
                ttsReady = true
            }
        }
    }
    private val tone = ToneGenerator(AudioManager.STREAM_MUSIC, VOLUME)
    private val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(VibratorManager::class.java).defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    }

    fun play(events: List<PromptEvent>) {
        events.forEach { e ->
            runCatching {
                when (e) {
                    is PromptEvent.Say ->
                        if (ttsReady) {
                            // Repeats (interrupt = false) never cut off a running
                            // announcement; they are simply dropped while speaking.
                            if (e.interrupt || !tts.isSpeaking) {
                                tts.speak(e.textDe, TextToSpeech.QUEUE_FLUSH, null, e.textDe.hashCode().toString())
                            }
                        } else {
                            tone.startTone(ToneGenerator.TONE_PROP_BEEP, SHORT_MS)
                        }
                    is PromptEvent.Tone -> when (e.kind) {
                        ToneKind.Countdown, ToneKind.Confirm, ToneKind.Encourage ->
                            tone.startTone(ToneGenerator.TONE_PROP_BEEP, SHORT_MS)
                        ToneKind.Start ->
                            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, LONG_MS)
                    }
                    is PromptEvent.Haptic -> when (e.kind) {
                        HapticKind.Confirm ->
                            vibrator.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
                    }
                }
            }
        }
    }

    fun release() {
        runCatching { tts.shutdown() }
        runCatching { tone.release() }
    }

    private companion object {
        const val VOLUME = 90
        const val SHORT_MS = 150
        const val LONG_MS = 450
    }
}
