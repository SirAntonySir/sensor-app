package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private class FakeSpiroFileIo : SpiroFileIo {
    val files = mutableMapOf<String, String>()
    override fun writeText(relativePath: String, text: String) { files[relativePath] = text }
    override fun readText(relativePath: String): String? = files[relativePath]
    override fun list(relativeDir: String): List<String> {
        val prefix = if (relativeDir.isEmpty()) "" else "$relativeDir/"
        return files.keys.filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix).substringBefore('/') }
            .distinct()
    }
    override fun delete(relativePath: String) {
        files.keys.filter { it == relativePath || it.startsWith("$relativePath/") }
            .forEach { files.remove(it) }
    }
    override fun absolutePath(relativePath: String): String = "/fake/$relativePath"
}

class SpirometrySessionStoreTest {
    private val samples = listOf(SpiroSample(1L, 1000.0), SpiroSample(2L, 1000.5))
    private fun meta(index: Int) = AttemptMeta(
        index = index, startedAtEpochMs = 100L + index, sensorSource = "mock",
        deviceModel = "test", appVersion = "dev", analysisVersion = 1,
    )

    @Test
    fun sessionRoundTrip() {
        val store = SpirometrySessionStore(FakeSpiroFileIo())
        val s = store.startSession(1000L)
        assertEquals("session-1000", s.id)
        store.appendAttempt(s.id, samples, meta(0))
        store.appendAttempt(s.id, samples, meta(1))
        assertEquals(2, store.session(s.id)?.attemptCount)
        assertEquals(samples, store.attemptSamples(s.id, 1))
        assertEquals("mock", store.attemptMeta(s.id, 0)?.sensorSource)
    }

    @Test
    fun sessionsNewestFirst() {
        val store = SpirometrySessionStore(FakeSpiroFileIo())
        store.startSession(1000L)
        store.startSession(2000L)
        assertEquals(listOf("session-2000", "session-1000"), store.sessions().map { it.id })
    }

    @Test
    fun deleteRemovesSession() {
        val store = SpirometrySessionStore(FakeSpiroFileIo())
        val s = store.startSession(1000L)
        store.appendAttempt(s.id, samples, meta(0))
        store.delete(s.id)
        assertNull(store.session(s.id))
        assertEquals(emptyList(), store.sessions())
    }

    @Test
    fun corruptSessionJsonIsSkippedNotFatal() {
        val io = FakeSpiroFileIo()
        val store = SpirometrySessionStore(io)
        store.startSession(1000L)
        store.startSession(2000L)
        io.files["session-1000/session.json"] = "{ truncated"
        assertEquals(listOf("session-2000"), store.sessions().map { it.id })
        assertNull(store.session("session-1000"))
    }
}
