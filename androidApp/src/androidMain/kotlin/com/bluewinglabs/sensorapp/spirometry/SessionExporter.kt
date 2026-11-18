package com.bluewinglabs.sensorapp.spirometry

import android.content.Context
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Packs one spirometry session folder into a zip for the system share sheet. */
object SessionExporter {
    /** Writes `cacheDir/spiro-export/<sessionId>.zip` with every file of [sessionDir]. */
    fun zip(context: Context, sessionDir: File, sessionId: String): File {
        val outDir = File(context.cacheDir, "spiro-export").apply { mkdirs() }
        val out = File(outDir, "$sessionId.zip")
        if (out.exists()) out.delete()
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
