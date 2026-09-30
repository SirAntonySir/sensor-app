package com.bluewinglabs.sensorapp.spirometry.store

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs

/**
 * iOS (Kotlin/Native) implementation of [SpiroFileIo] backed by [NSFileManager]
 * for directory ops and POSIX for file writes — following the same pattern as
 * [com.bluewinglabs.sensorapp.sensor.IosSensorLogger].
 *
 * @param baseDir The absolute path to the root directory (no trailing slash).
 */
@OptIn(ExperimentalForeignApi::class)
class IosSpiroFileIo(private val baseDir: String) : SpiroFileIo {

    private val fm = NSFileManager.defaultManager

    /**
     * Resolve [rel] against [baseDir]. An empty [rel] returns [baseDir] itself,
     * avoiding a trailing-slash path that [NSFileManager.contentsOfDirectoryAtPath]
     * may reject on some OS versions.
     */
    private fun path(rel: String): String =
        if (rel.isEmpty()) baseDir else "$baseDir/$rel"

    override fun writeText(relativePath: String, text: String) {
        val p = path(relativePath)
        // Derive parent directory using plain Kotlin string ops — avoids NSString cast issues.
        val dir = p.substringBeforeLast('/')
        fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        // Use POSIX write (same idiom as IosSensorLogger) — NSString.writeToFile extension
        // is not consistently available in Kotlin/Native interop.
        val fp = fopen(p, "w") ?: return
        try {
            fputs(text, fp)
        } finally {
            fclose(fp)
        }
    }

    override fun readText(relativePath: String): String? =
        NSString.stringWithContentsOfFile(path(relativePath), NSUTF8StringEncoding, null) as String?

    override fun list(relativeDir: String): List<String> =
        (fm.contentsOfDirectoryAtPath(path(relativeDir), null) as? List<*>)
            ?.filterIsInstance<String>() ?: emptyList()

    override fun delete(relativePath: String) {
        fm.removeItemAtPath(path(relativePath), error = null)
    }

    override fun absolutePath(relativePath: String): String = path(relativePath)
}
