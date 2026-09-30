package com.bluewinglabs.sensorapp.spirometry.store

/**
 * Platform-independent file I/O seam for spirometry session storage.
 *
 * All paths are relative to a platform-specific base directory injected
 * at construction time. This is a plain interface (not expect/actual) so
 * the desktop JVM target does not need an implementation.
 */
interface SpiroFileIo {
    /** Write [text] to [relativePath], creating parent directories as needed. */
    fun writeText(relativePath: String, text: String)

    /** Read [relativePath] as a string, or null if the file does not exist. */
    fun readText(relativePath: String): String?

    /** List the immediate children of [relativeDir] by name; empty list if missing. */
    fun list(relativeDir: String): List<String>

    /** Delete [relativePath] recursively; no-op if missing. */
    fun delete(relativePath: String)

    /** Return the absolute filesystem path for [relativePath]. */
    fun absolutePath(relativePath: String): String
}
