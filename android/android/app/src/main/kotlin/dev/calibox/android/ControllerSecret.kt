package dev.calibox.android

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.SecureRandom

internal object ControllerSecret {
    private const val FILE_NAME = "controller.secret"
    private const val HEX = "0123456789abcdef"

    private fun file(context: Context): File = File(VpnCore.storage(context), FILE_NAME)

    @Throws(IOException::class)
    fun getOrCreate(context: Context): String {
        val target = file(context)
        if (target.isFile()) {
            val existing = VpnCore.read(target, 256).trim()
            if (existing.length >= 32 && existing.all { it in HEX }) return existing
        }
        val generated = generateHex()
        AtomicFiles.write(target, generated + "\n")
        return generated
    }

    internal fun generateHex(bytesCount: Int = 32): String {
        val bytes = ByteArray(bytesCount)
        SecureRandom().nextBytes(bytes)
        val out = StringBuilder(bytesCount * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            out.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
        }
        return out.toString()
    }
}
