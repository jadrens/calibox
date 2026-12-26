package dev.calibox.android

import android.content.Context
import android.content.Intent
import dev.calibox.android.app.Ui

/** How far the core is with a database that the rules need, read from its log. */
class GeoDownload(val file: String, val received: Long, val total: Long) {
    fun text(): String {
        val size = if (total > 0) " / " + Ui.bytes(total) else ""
        val bytes = if (received > 0) Ui.bytes(received) + size else ""
        return Lang.text(R.string.geo_downloading, file, bytes).trim()
    }

    companion object {
        const val ACTION: String = "dev.calibox.android.GEO_DOWNLOAD"
        private const val FILE = "file"
        private const val RECEIVED = "received"
        private const val TOTAL = "total"

        /** For the VPN service, which prepares the profile in a process of its own. */
        @Volatile
        var listener: ((GeoDownload?) -> Unit)? = null

        fun parse(line: String): GeoDownload? {
            val fields = line.substringAfter("downloading a missing database ", "").trim().split(' ')
            fun field(name: String): String? =
                fields.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.trim('"')
            return GeoDownload(
                field(FILE) ?: return null,
                field(RECEIVED)?.toLongOrNull() ?: 0,
                field(TOTAL)?.toLongOrNull() ?: 0
            )
        }

        /** Tells the app window, whichever process this is. `null`: no download is running. */
        fun report(context: Context, progress: GeoDownload?) {
            listener?.invoke(progress)
            val intent = Intent(ACTION).setPackage(context.packageName)
            if (progress != null) {
                intent.putExtra(FILE, progress.file)
                    .putExtra(RECEIVED, progress.received).putExtra(TOTAL, progress.total)
            }
            context.sendBroadcast(intent)
        }

        fun from(intent: Intent): GeoDownload? = intent.getStringExtra(FILE)?.let {
            GeoDownload(it, intent.getLongExtra(RECEIVED, 0), intent.getLongExtra(TOTAL, 0))
        }
    }
}
