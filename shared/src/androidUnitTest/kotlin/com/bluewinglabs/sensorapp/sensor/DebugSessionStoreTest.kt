package com.bluewinglabs.sensorapp.sensor

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DebugSessionStoreTest {

    private val dir = File.createTempFile("debug-sessions", null).apply {
        delete()
        mkdirs()
    }
    private val store = DebugSessionStore(dir)

    @AfterTest
    fun cleanup() {
        dir.deleteRecursively()
    }

    private fun reading(t: Long, p: Double = 1000.25) = PressureReading(pressure = p, timestampMs = t)

    @Test
    fun appendedReadingsAreWrittenAsCsvWithHeader() {
        val session = store.startSession(source = "barometer", startedAtMs = 1700000000000)
        session.append(reading(10, 999.5))
        session.append(reading(30, 1000.5))
        session.finish()

        val text = File(dir, "session-1700000000000.csv").readText()
        assertEquals(
            listOf(
                SensorLogFormat.HEADER,
                "10,999.5,barometer,debug",
                "30,1000.5,barometer,debug",
            ),
            text.trim().lines(),
        )
    }

    @Test
    fun finishingWithoutReadingsDiscardsTheSession() {
        val session = store.startSession(source = "mock", startedAtMs = 42)
        assertTrue(File(dir, "session-42.csv").exists(), "session file should exist while open")

        session.finish()

        assertTrue(store.sessions().isEmpty(), "empty session should be discarded")
        assertTrue(!File(dir, "session-42.csv").exists(), "empty session file should be deleted")
    }

    @Test
    fun sessionsAreListedNewestFirstWithStartTimeAndSize() {
        store.startSession(source = "mock", startedAtMs = 1000).apply {
            append(reading(1))
            finish()
        }
        store.startSession(source = "mock", startedAtMs = 2000).apply {
            append(reading(2))
            finish()
        }

        val sessions = store.sessions()
        assertEquals(listOf(2000L, 1000L), sessions.map { it.startedAtMs })
        assertTrue(sessions.all { it.sizeBytes > 0 })
    }

    @Test
    fun deleteRemovesTheSessionFile() {
        store.startSession(source = "mock", startedAtMs = 7).apply {
            append(reading(1))
            finish()
        }
        val sessions = store.sessions()
        assertEquals(1, sessions.size)

        store.delete(sessions.single())

        assertTrue(store.sessions().isEmpty())
    }
}
