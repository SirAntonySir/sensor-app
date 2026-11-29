package com.bluewinglabs.sensorapp.ui.spirometry

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.bluewinglabs.sensorapp.spirometry.guided.HapticKind
import com.bluewinglabs.sensorapp.spirometry.guided.PromptEvent
import com.bluewinglabs.sensorapp.spirometry.guided.ToneKind
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Renders machine prompt events. Native German TTS per spec §4; never blocks the flow.
 * Announcements with an id are reported back through [drainFinished] once spoken, dropped
 * or cut off, so the flow can wait for them (TTS callbacks arrive on a binder thread).
 */
class PromptPlayer(context: Context) {
    @Volatile private var ttsReady = false
    private lateinit var tts: TextToSpeech
    private val finished = ConcurrentLinkedQueue<String>()
    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.language = Locale.GERMAN
                ttsReady = true
            }
        }
        tts.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    utteranceId?.let(finished::add)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    utteranceId?.let(finished::add)
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    utteranceId?.let(finished::add)
                }
            },
        )
    }

    /** Ids of announcements finished since the last call. */
    fun drainFinished(): List<String> = generateSequence { finished.poll() }.toList()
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
                                val utteranceId = e.id ?: e.textDe.hashCode().toString()
                                tts.speak(e.textDe, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                            }
                        } else {
                            tone.startTone(ToneGenerator.TONE_PROP_BEEP, SHORT_MS)
                            e.id?.let(finished::add)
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
