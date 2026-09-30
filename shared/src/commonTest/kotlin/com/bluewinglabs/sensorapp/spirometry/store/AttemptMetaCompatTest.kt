package com.bluewinglabs.sensorapp.spirometry.store

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AttemptMetaCompatTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun legacyPhase1JsonDecodesWithDefaults() {
        // Verbatim shape of a Phase 1 meta file — must keep decoding forever.
        val legacy = """{"index":0,"startedAtEpochMs":1,"sensorSource":"mock",
            "deviceModel":"d","appVersion":"v","analysisVersion":1,
            "calibrationId":null,"calibrationLPerHpa":0.01,
            "baselinePressureHpa":1000.0,"temperatureC":null}""".trimIndent()
        val meta = json.decodeFromString(AttemptMeta.serializer(), legacy)
        assertFalse(meta.guided)
        assertNull(meta.exhaleStartNs)
        assertNull(meta.exhaleEndNs)
    }

    @Test
    fun guidedFieldsRoundTrip() {
        val meta = AttemptMeta(
            index = 1, startedAtEpochMs = 2, sensorSource = "barometer",
            deviceModel = "d", appVersion = "v", analysisVersion = 1,
            guided = true, exhaleStartNs = 10L, exhaleEndNs = 20L,
        )
        val decoded = json.decodeFromString(AttemptMeta.serializer(),
            json.encodeToString(AttemptMeta.serializer(), meta))
        assertTrue(decoded.guided)
        assertEquals(10L, decoded.exhaleStartNs)
        assertEquals(20L, decoded.exhaleEndNs)
    }
}
