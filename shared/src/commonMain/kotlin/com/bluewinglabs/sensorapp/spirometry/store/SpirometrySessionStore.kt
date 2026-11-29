package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_BOX_TAU_S
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class AttemptMeta(
    val index: Int,
    // wall clock — spec §2 requires time of day
    val startedAtEpochMs: Long,
    // "barometer" | "mock"
    val sensorSource: String,
    val deviceModel: String,
    val appVersion: String,
    val analysisVersion: Int,
    val calibrationId: String? = null,
    // legacy volume-model factor (analysis <= v6); ignored since v7
    val calibrationLPerHpa: Double? = null,
    // flow-meter factor (v7), L/(hPa*s); null = uncalibrated
    val calibrationLPerHpaS: Double? = null,
    // doubles as ambient pressure (spec §2 Umgebung)
    val baselinePressureHpa: Double? = null,
    // not measurable on-device yet; spec §10 open point
    val temperatureC: Double? = null,
    // recorded via the Phase 2 guided flow
    val guided: Boolean = false,
    // live-detected manoeuvre window (analysis hint only)
    val exhaleStartNs: Long? = null,
    val exhaleEndNs: Long? = null,
    // live-detected forced inspiration after the blow
    val forcedInhaleStartNs: Long? = null,
    val forcedInhaleEndNs: Long? = null,
    // vent time constant the live detection used
    val boxTauS: Double? = null,
)

@Serializable
// Leaky: legacy (analysis <= v6) verdict, kept so old session files still decode.
enum class BoxCheckStatus { Ok, Blocked, Leaky, PoorFit, NoBlow }

@Serializable
data class BoxCheckMeta(
    val status: BoxCheckStatus,
    val baselineHpa: Double,
    val tauS: Double? = null,
    val r2: Double? = null,
)

/** Vent time constant for the flow model: the box check's fit when it passed, else the default. */
fun BoxCheckMeta.boxTauS(): Double = tauS?.takeIf { status == BoxCheckStatus.Ok } ?: DEFAULT_BOX_TAU_S

@Serializable
data class SessionMeta(
    // "session-<epochMs>"
    val id: String,
    val startedAtEpochMs: Long,
    val attemptCount: Int = 0,
    val bestAttemptIndex: Int? = null,
    val boxCheck: BoxCheckMeta? = null,
    val acceptedCount: Int = 0,
)

class SpirometrySessionStore(private val io: SpiroFileIo) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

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

    fun saveBoxCheck(sessionId: String, samples: List<SpiroSample>, meta: BoxCheckMeta) {
        io.writeText("$sessionId/boxcheck.csv", SpiroCsv.encode(samples))
        session(sessionId)?.let { updateSession(it.copy(boxCheck = meta)) }
    }

    fun boxCheckSamples(sessionId: String): List<SpiroSample> =
        io.readText("$sessionId/boxcheck.csv")?.let(SpiroCsv::decode) ?: emptyList()

    fun sessionDirPath(sessionId: String): String = io.absolutePath(sessionId)

    fun session(sessionId: String): SessionMeta? = io.readText("$sessionId/session.json")?.let {
        runCatching { json.decodeFromString(SessionMeta.serializer(), it) }.getOrNull()
    }

    fun updateSession(meta: SessionMeta) {
        io.writeText("${meta.id}/session.json", json.encodeToString(SessionMeta.serializer(), meta))
    }

    fun sessions(): List<SessionMeta> = io.list("").filter { it.startsWith("session-") }
        .mapNotNull { session(it) }
        .sortedByDescending { it.startedAtEpochMs }

    fun attemptMeta(sessionId: String, index: Int): AttemptMeta? = io.readText("$sessionId/attempt-$index.meta.json")
        ?.let { json.decodeFromString(AttemptMeta.serializer(), it) }

    fun attemptSamples(sessionId: String, index: Int): List<SpiroSample> =
        io.readText("$sessionId/attempt-$index.csv")?.let(SpiroCsv::decode) ?: emptyList()

    fun attemptCsvPath(sessionId: String, index: Int): String = io.absolutePath("$sessionId/attempt-$index.csv")

    fun delete(sessionId: String) = io.delete(sessionId)
}
