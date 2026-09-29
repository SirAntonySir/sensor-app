package com.cloudhaus.sensorapp.spirometry.guided

import kotlin.test.Test
import kotlin.test.assertEquals

class GuidedPromptsDeTest {
    @Test
    fun spec3AnnouncementsAreVerbatim() {
        assertEquals("Atmen Sie ruhig und normal weiter.", GuidedPromptsDe.TIDAL)
        assertEquals("Jetzt so tief einatmen wie möglich.", GuidedPromptsDe.MAX_INHALE)
        assertEquals("Ausstoßen! Weiter! Weiter!", GuidedPromptsDe.EXHALE)
        assertEquals("Weiter! Weiter!", GuidedPromptsDe.EXHALE_MORE)
        assertEquals("Sie können normal weiteratmen.", GuidedPromptsDe.RECOVERY)
    }
}
