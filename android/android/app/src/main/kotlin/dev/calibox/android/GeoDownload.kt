package dev.calibox.android

import android.content.Context
import android.content.Intent
import dev.calibox.android.app.Ui
import java.io.File

/** How far the core is with a database that the rules need, read from its log or daemon status. */
class GeoDownload(val file: String, val received: Long, val total: Long) {
    fun percent(): Int? = GeoDownloadState.percent(received, total)

    fun permille(): Int? = GeoDownloadState.permille(received, total)

    fun text(): String {
        val detail = GeoDownloadState.formatDetail(
            received,
            total,
            { Ui.bytes(it) },
            Lang.text(R.string.profile_stage_connecting)
        )
        return Lang.text(R.string.geo_downloading, file, detail).trim()
    }

    internal fun toRecord(): GeoDownloadState.Record =
        GeoDownloadState.Record(file, received, total)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GeoDownload) return false
        return file == other.file && received == other.received && total == other.total
    }

    override fun hashCode(): Int {
        var result = file.hashCode()
        result = 31 * result + received.hashCode()
        result = 31 * result + total.hashCode()
        return result
    }

    companion object {
        const val ACTION: String = "dev.calibox.android.GEO_DOWNLOAD"
        private const val FILE = "file"
        private const val RECEIVED = "received"
        private const val TOTAL = "total"
        private const val SNAPSHOT_NAME = "geo_download.json"

        /** For the VPN service, which prepares the profile in a process of its own. */
        @Volatile
        var listener: ((GeoDownload?) -> Unit)? = null

        internal fun fromRecord(record: GeoDownloadState.Record?): GeoDownload? =
            record?.let { GeoDownload(it.file, it.received, it.total) }

        fun parse(line: String): GeoDownload? =
            fromRecord(GeoDownloadState.parseDownloadLine(line))

        fun parseInstalled(line: String): String? =
            GeoDownloadState.parseInstalledLine(line)

        fun snapshotFile(context: Context): File =
            File(VpnCore.dir(context), SNAPSHOT_NAME)

        /** Active VPN-mode download recorded across `:service` and UI processes, if fresh. */
        fun current(context: Context): GeoDownload? {
            val file = snapshotFile(context)
            if (!VpnCore.running(context)) {
                file.delete()
                return null
            }
            return fromRecord(GeoDownloadState.readSnapshot(file))
        }

        /** Tells the app window, whichever process this is. `null`: no download is running. */
        fun report(context: Context, progress: GeoDownload?) {
            GeoDownloadState.writeSnapshot(snapshotFile(context), progress?.toRecord())
            listener?.invoke(progress)
            val intent = Intent(ACTION).setPackage(context.packageName)
            if (progress != null) {
                intent.putExtra(FILE, progress.file)
                    .putExtra(RECEIVED, progress.received)
                    .putExtra(TOTAL, progress.total)
            }
            context.sendBroadcast(intent)
        }

        fun from(intent: Intent): GeoDownload? = intent.getStringExtra(FILE)?.let {
            GeoDownload(it, intent.getLongExtra(RECEIVED, 0), intent.getLongExtra(TOTAL, 0))
        }
    }
}
