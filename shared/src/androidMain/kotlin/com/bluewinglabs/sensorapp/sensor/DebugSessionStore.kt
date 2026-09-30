package com.bluewinglabs.sensorapp.sensor

import java.io.File

/**
 * Persists sensor-debug sessions as one CSV file each (`session-<startMs>.csv`,
 * [SensorLogFormat] schema with exercise = "debug") under [dir]. Sessions with
 * no readings are deleted on [DebugSession.finish].
 */
class DebugSessionStore(private val dir: File) {

    fun startSession(source: String, startedAtMs: Long): DebugSession {
        dir.mkdirs()
        val file = File(dir, "session-$startedAtMs.csv")
        file.writeText(SensorLogFormat.HEADER + "\n")
        return DebugSession(file, source)
    }

    /** Saved sessions, newest first. */
    fun sessions(): List<DebugSessionInfo> =
        (dir.listFiles() ?: emptyArray())
            .mapNotNull { file ->
                file.name
                    .removePrefix("session-").removeSuffix(".csv")
                    .toLongOrNull()
                    ?.let { DebugSessionInfo(file, it, file.length()) }
            }
            .sortedByDescending { it.startedAtMs }

    fun delete(session: DebugSessionInfo) {
        session.file.delete()
    }
}

data class DebugSessionInfo(
    val file: File,
    val startedAtMs: Long,
    val sizeBytes: Long,
)

class DebugSession internal constructor(
    private val file: File,
    private val source: String,
) {
    private var readingCount = 0

    fun append(reading: PressureReading) {
        file.appendText(SensorLogFormat.line(reading, source, "debug") + "\n")
        readingCount++
    }

    fun finish() {
        if (readingCount == 0) file.delete()
    }
}
