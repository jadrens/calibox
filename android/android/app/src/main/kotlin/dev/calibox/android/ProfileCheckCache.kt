package dev.calibox.android

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Stamp cache for `calibox-core -t` config verification and GEO database fingerprinting.
 *
 * A stamp is only written after verification succeeds. Any change to the compiled config content
 * (SHA-256), kernel binary (mtime:size), or GEO database files (mtime:size) invalidates the stamp
 * so modified or broken configs are always re-verified before use.
 */
internal object ProfileCheckCache {
    private val GEO_NAMES = listOf("geoip.dat", "geosite.dat", "geoapp.dat", "asn.mmdb", "country.mmdb")

    fun fileStamp(file: File?): String {
        return if (file != null && file.isFile) "${file.lastModified()}:${file.length()}" else "missing"
    }

    fun geoStamp(workDir: File): String {
        val byLower = HashMap<String, File>()
        val children = workDir.listFiles()
        if (children != null) {
            for (child in children) {
                if (child.isFile) {
                    byLower[child.name.lowercase()] = child
                }
            }
        }
        return GEO_NAMES.joinToString(",") { name ->
            val file = byLower[name]
            if (file != null) "$name=${file.lastModified()}:${file.length()}" else "$name=missing"
        }
    }

    @Throws(IOException::class)
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16384)
            var count: Int
            while (input.read(buf).also { count = it } != -1) {
                digest.update(buf, 0, count)
            }
        }
        val bytes = digest.digest()
        val hex = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0F])
        }
        return hex.toString()
    }

    @Throws(IOException::class)
    fun buildCheckStamp(compiledConfig: File, kernelBinary: File, workDir: File): String {
        return listOf(
            "v1",
            "cfg=${sha256Hex(compiledConfig)}",
            "bin=${fileStamp(kernelBinary)}",
            "geo=${geoStamp(workDir)}",
        ).joinToString("|")
    }

    fun isVerified(stampFile: File, expectedStamp: String): Boolean {
        if (expectedStamp.isEmpty() || !stampFile.isFile) return false
        return try {
            val raw = stampFile.readText(StandardCharsets.UTF_8).trim()
            raw == expectedStamp
        } catch (_: IOException) {
            false
        }
    }

    fun recordVerified(stampFile: File, stamp: String) {
        try {
            AtomicFiles.write(stampFile, stamp)
        } catch (_: IOException) {
        }
    }

    fun clearVerified(stampFile: File) {
        try {
            stampFile.delete()
        } catch (_: Exception) {
        }
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
