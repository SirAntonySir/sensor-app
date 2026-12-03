package com.bluewinglabs.sensorapp.spirometry.guided

import kotlin.test.Test
import kotlin.test.assertEquals

class GuidedPromptsDeTest {
    /**
     * Field-revised instruction texts (2026-09-29): these deliberately
     * supersede the terse §3-verbatim announcements after the first real box
     * session showed they confused the user mid-manoeuvre. The spec text is
     * to be updated to match; §6 P6 stays verbatim.
     */
    @Test
    fun instructionTextsAreStable() {
        assertEquals(
            "Mund weg vom Mundstück und ruhig durchatmen. Beim Ton tief einatmen, so voll wie möglich, " +
                "dann das Mundstück fest umschließen und so fest und lange wie möglich pusten.",
            GuidedPromptsDe.PREPARE,
        )
        assertEquals("Weiter pusten! Weiter!", GuidedPromptsDe.EXHALE_MORE)
        assertEquals("Und jetzt sofort kräftig einatmen!", GuidedPromptsDe.FORCED_INHALE)
        assertEquals("Mund weg vom Mundstück und ruhig weiteratmen.", GuidedPromptsDe.RECOVERY)
    }

    @Test
    fun speechFallbackScalesWithTextAndIsCapped() {
        assertEquals(4.0, GuidedTuning.speechFallbackS("x".repeat(12)), 1e-9)
        assertEquals(GuidedTuning.SPEECH_FALLBACK_MAX_S, GuidedTuning.speechFallbackS("x".repeat(1000)), 1e-9)
    }
}
