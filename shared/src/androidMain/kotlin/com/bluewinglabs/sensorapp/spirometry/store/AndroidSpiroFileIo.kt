package com.bluewinglabs.sensorapp.spirometry.store

import java.io.File

/**
 * Android (JVM) implementation of [SpiroFileIo] backed by [java.io.File].
 *
 * @param baseDir The root directory under which all relative paths are resolved.
 */
class AndroidSpiroFileIo(private val baseDir: File) : SpiroFileIo {

    override fun writeText(relativePath: String, text: String) {
        val f = File(baseDir, relativePath)
        f.parentFile?.mkdirs()
        f.writeText(text)
    }

    override fun readText(relativePath: String): String? =
        File(baseDir, relativePath).takeIf { it.isFile }?.readText()

    override fun list(relativeDir: String): List<String> =
        File(baseDir, relativeDir).listFiles()?.map { it.name } ?: emptyList()

    override fun delete(relativePath: String) {
        File(baseDir, relativePath).deleteRecursively()
    }

    override fun absolutePath(relativePath: String): String =
        File(baseDir, relativePath).absolutePath
}
