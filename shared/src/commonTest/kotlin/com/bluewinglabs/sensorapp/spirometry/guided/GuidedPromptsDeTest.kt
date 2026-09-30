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
        assertEquals("Einfach ruhig und normal durch das Mundstück weiteratmen.", GuidedPromptsDe.TIDAL)
        assertEquals("Jetzt durch das Mundstück so tief einatmen, wie du kannst — ganz voll machen!", GuidedPromptsDe.MAX_INHALE)
        assertEquals(
            "Jetzt so fest und schnell wie möglich in das Mundstück pusten — und weiterpusten, bis keine Luft mehr kommt!",
            GuidedPromptsDe.EXHALE,
        )
        assertEquals("Weiter pusten! Weiter!", GuidedPromptsDe.EXHALE_MORE)
        assertEquals("Sie können normal weiteratmen.", GuidedPromptsDe.RECOVERY) // §3 P6, verbatim
    }
}
