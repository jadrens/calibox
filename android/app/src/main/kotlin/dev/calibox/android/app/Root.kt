package dev.calibox.android.app

import dev.calibox.android.Lang
import dev.calibox.android.R
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/** Runs shell scripts through su. Magisk and KernelSU show their grant prompt on first use.  */
internal object Root {
    fun available(): Boolean {
        try {
            val result = run("id -u", 15)
            return result.ok() && result.output.trim { it <= ' ' } == "0"
        } catch (e: IOException) {
            return false
        }
    }

    /** Runs the script with stderr merged into stdout; a timeout kills su and fails.  */
    @Throws(IOException::class)
    fun run(script: String, timeoutSeconds: Int): Result {
        val process: Process
        try {
            process = ProcessBuilder("su").redirectErrorStream(true).start()
        } catch (e: IOException) {
            throw IOException(Lang.text(R.string.err_no_su), e)
        }
        val output = ByteArrayOutputStream()
        val reader = Thread(Runnable {
            try {
                process.getInputStream().use { input ->
                    val buffer = ByteArray(4096)
                    var count: Int
                    while ((input.read(buffer).also { count = it }) != -1) {
                        synchronized(output) {
                            if (output.size() < 1024 * 1024) output.write(buffer, 0, count)
                        }
                    }
                }
            } catch (ignored: IOException) {
            }
        }, "su-output")
        reader.start()
        try {
            process.getOutputStream().use { input ->
                input.write(script.toByteArray(StandardCharsets.UTF_8))
                input.write("\nexit $?\n".toByteArray(StandardCharsets.UTF_8))
            }
        } catch (ignored: IOException) {
            // su may refuse and exit before reading the script; the exit code reports it.
        }
        try {
            if (!process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw IOException(Lang.text(R.string.err_root_timeout))
            }
            reader.join(2000)
        } catch (e: InterruptedException) {
            process.destroyForcibly()
            Thread.currentThread().interrupt()
            throw IOException(Lang.text(R.string.err_root_interrupted), e)
        }
        synchronized(output) {
            return Result(
                process.exitValue(),
                String(output.toByteArray(), StandardCharsets.UTF_8)
            )
        }
    }

    /** Single-quotes a value for /system/bin/sh.  */
    fun quote(value: String): String {
        return "'" + value.replace("'", "'\\''") + "'"
    }

    internal class Result(val code: Int, val output: String) {
        fun ok(): Boolean {
            return code == 0
        }
    }
}
