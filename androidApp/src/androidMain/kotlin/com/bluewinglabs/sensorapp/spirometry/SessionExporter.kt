package com.bluewinglabs.sensorapp.spirometry

import android.content.Context
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Packs one spirometry session folder into a zip for the system share sheet. */
object SessionExporter {
    /** Replaces the contents of `cacheDir/spiro-export/` with `<sessionId>.zip` with every file of [sessionDir]. */
    fun zip(context: Context, sessionDir: File, sessionId: String): File {
        val outDir = File(context.cacheDir, "spiro-export")
        // Health data copies must not accumulate: drop every earlier export first.
        outDir.deleteRecursively()
        outDir.mkdirs()
        val out = File(outDir, "$sessionId.zip")
        ZipOutputStream(out.outputStream().buffered()).use { zos ->
            sessionDir.walkTopDown()
                .filter { it.isFile }
                .sortedBy { it.path }
                .forEach { file ->
                    zos.putNextEntry(ZipEntry(file.relativeTo(sessionDir).invariantSeparatorsPath))
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
        }
        return out
    }
}
