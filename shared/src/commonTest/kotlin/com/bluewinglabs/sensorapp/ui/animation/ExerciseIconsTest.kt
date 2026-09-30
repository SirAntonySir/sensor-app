package com.bluewinglabs.sensorapp.ui.animation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExerciseIconsTest {
    @Test
    fun animatedExercisesMapToTheirSlugs() {
        assertEquals("floatball", exerciseIconSlug("FloatBall"))
        assertEquals("windmill", exerciseIconSlug("Windmill"))
        assertEquals("candle", exerciseIconSlug("Candle"))
        assertEquals("dandelion", exerciseIconSlug("Dandelion"))
    }

    @Test
    fun nonAnimatedExercisesHaveNoIcon() {
        assertNull(exerciseIconSlug("MIE"))
        assertNull(exerciseIconSlug("CountingBreaths"))
        assertNull(exerciseIconSlug("TimedBreaths"))
        assertNull(exerciseIconSlug("Whatever"))
    }

    @Test
    fun slugsAreUnique() {
        val slugs = ExerciseIcons.map { it.slug }
        assertEquals(slugs.size, slugs.toSet().size)
    }
}
