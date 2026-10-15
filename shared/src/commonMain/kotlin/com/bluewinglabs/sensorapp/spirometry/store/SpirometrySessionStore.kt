package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class AttemptMeta(
    val index: Int,
    val startedAtEpochMs: Long,       // wall clock — spec §2 requires time of day
    val sensorSource: String,         // "barometer" | "mock"
    val deviceModel: String,
    val appVersion: String,
    val analysisVersion: Int,
    val calibrationId: String? = null,
    val calibrationLPerHpa: Double? = null,
    val baselinePressureHpa: Double? = null,  // doubles as ambient pressure (spec §2 Umgebung)
    val temperatureC: Double? = null,          // not measurable on-device yet; spec §10 open point
    val guided: Boolean = false,               // recorded via the Phase 2 guided flow
    val exhaleStartNs: Long? = null,           // live-detected manoeuvre window (analysis hint only)
    val exhaleEndNs: Long? = null,
    val forcedInhaleStartNs: Long? = null,     // live-detected forced inspiration after the blow
    val forcedInhaleEndNs: Long? = null,
)

@Serializable
data class SessionMeta(
    val id: String,                    // "session-<epochMs>"
    val startedAtEpochMs: Long,
    val attemptCount: Int = 0,
    val bestAttemptIndex: Int? = null,
)

class SpirometrySessionStore(private val io: SpiroFileIo) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun startSession(startedAtEpochMs: Long): SessionMeta {
        val meta = SessionMeta(id = "session-$startedAtEpochMs", startedAtEpochMs = startedAtEpochMs)
        io.writeText("${meta.id}/session.json", json.encodeToString(SessionMeta.serializer(), meta))
        return meta
    }

    fun appendAttempt(sessionId: String, samples: List<SpiroSample>, meta: AttemptMeta) {
        io.writeText("$sessionId/attempt-${meta.index}.csv", SpiroCsv.encode(samples))
        io.writeText("$sessionId/attempt-${meta.index}.meta.json", json.encodeToString(AttemptMeta.serializer(), meta))
        session(sessionId)?.let { s ->
            updateSession(s.copy(attemptCount = maxOf(s.attemptCount, meta.index + 1)))
        }
    }

    fun session(sessionId: String): SessionMeta? =
        io.readText("$sessionId/session.json")?.let {
            runCatching { json.decodeFromString(SessionMeta.serializer(), it) }.getOrNull()
        }

    fun updateSession(meta: SessionMeta) {
        io.writeText("${meta.id}/session.json", json.encodeToString(SessionMeta.serializer(), meta))
    }

    fun sessions(): List<SessionMeta> =
        io.list("").filter { it.startsWith("session-") }
            .mapNotNull { session(it) }
            .sortedByDescending { it.startedAtEpochMs }

    fun attemptMeta(sessionId: String, index: Int): AttemptMeta? =
        io.readText("$sessionId/attempt-$index.meta.json")
            ?.let { json.decodeFromString(AttemptMeta.serializer(), it) }

    fun attemptSamples(sessionId: String, index: Int): List<SpiroSample> =
        io.readText("$sessionId/attempt-$index.csv")?.let(SpiroCsv::decode) ?: emptyList()

    fun attemptCsvPath(sessionId: String, index: Int): String =
        io.absolutePath("$sessionId/attempt-$index.csv")

    fun delete(sessionId: String) = io.delete(sessionId)
}
