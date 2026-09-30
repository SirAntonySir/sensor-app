package com.bluewinglabs.sensorapp.spirometry.store

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AndroidSpiroFileIoTest {
    private fun newIo(): Pair<AndroidSpiroFileIo, File> {
        val dir = File.createTempFile("spiro", null).apply { delete(); mkdirs() }
        return AndroidSpiroFileIo(dir) to dir
    }

    @Test
    fun writeReadRoundTrip() {
        val (io, _) = newIo()
        io.writeText("s1/attempt-0.csv", "hello")
        assertEquals("hello", io.readText("s1/attempt-0.csv"))
    }

    @Test
    fun readMissingReturnsNull() {
        val (io, _) = newIo()
        assertNull(io.readText("nope.txt"))
    }

    @Test
    fun listAndRecursiveDelete() {
        val (io, _) = newIo()
        io.writeText("s1/a.csv", "a")
        io.writeText("s1/b.csv", "b")
        assertEquals(listOf("a.csv", "b.csv"), io.list("s1").sorted())
        io.delete("s1")
        assertEquals(emptyList(), io.list("s1"))
    }

    @Test
    fun listEmptyPathListsBaseDir() {
        val (io, _) = newIo()
        io.writeText("session-1/session.json", "{}")
        io.writeText("session-2/session.json", "{}")
        assertEquals(listOf("session-1", "session-2"), io.list("").sorted())
    }
}
