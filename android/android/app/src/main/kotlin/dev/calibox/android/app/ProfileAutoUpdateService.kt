package dev.calibox.android.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import dev.calibox.android.VpnCore
import dev.calibox.android.VpnCoreService
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Periodically checks subscriptions in the background via Android's JobScheduler so profiles
 * stay fresh even when the user does not open the app.
 */
class ProfileAutoUpdateService : JobService() {
    private val cancelled = AtomicBoolean(false)

    override fun onStartJob(params: JobParameters): Boolean {
        if (!running.compareAndSet(false, true)) return false
        cancelled.set(false)
        val ctx = applicationContext
        Thread({
            var anyFailed = false
            try {
                val profiles = ProfileStore.load(ctx)
                if (!profiles.hasAutoUpdate()) {
                    sync(ctx, false)
                    return@Thread
                }
                val due = profiles.due(System.currentTimeMillis())
                if (due.isEmpty()) return@Thread
                val toVpn = VpnCore.vpnMode(ctx)
                for (entry in due) {
                    if (cancelled.get()) break
                    try {
                        updateOne(ctx, entry, toVpn)
                    } catch (e: Exception) {
                        anyFailed = true
                        Log.w(TAG, "Background update failed for ${entry.name}: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                anyFailed = true
                Log.w(TAG, "Background auto-update check failed: ${e.message}")
            } finally {
                running.set(false)
                jobFinished(params, anyFailed && !cancelled.get())
            }
        }, "calibox-auto-update").start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        cancelled.set(true)
        return true
    }

    @Throws(Exception::class)
    private fun updateOne(ctx: Context, entry: Profiles.Entry, toVpn: Boolean) {
        val headers = ProfileDownload.parseHeaders(entry.headers)
        var proxy: Proxy? = null
        when (entry.proxyMode) {
            ProfileDownload.PROXY_CUSTOM -> proxy = ProfileDownload.parseProxy(entry.proxy)
            ProfileDownload.PROXY_CORE -> {
                val api = Endpoint.resolve(ctx).controller()
                val cfg = api.json("/configs")
                proxy = ProfileDownload.coreProxy(
                    cfg.optInt("mixed-port"), cfg.optInt("port"), cfg.optInt("socks-port")
                ) ?: throw IOException("core proxy port unavailable")
            }
        }
        val latestBefore = ProfileStore.load(ctx)
        if (latestBefore.get(entry.id) == null) return
        val activate = entry.id == latestBefore.active
        val store = ProfileStore.file(ctx, entry.id)
        val override = ProfileStore.overrideFile(ctx, entry.id).takeIf { it.isFile() }
        ProfileDownload.open(entry.url, headers, proxy, null).use { input ->
            VpnCore.installProfile(ctx, input, toVpn, store, activate, override)
        }
        if (activate) {
            val status = if (toVpn) Deployer.vpnStatus(ctx) else Deployer.status(ctx)
            if (status.daemonRunning) {
                if (toVpn) {
                    VpnCoreService.restart(ctx)
                } else {
                    Deployer.reloadRoot(ctx, Endpoint.resolve(ctx).controller())
                }
            } else if (!toVpn) {
                Deployer.refreshRootPanel(ctx)
            }
        }
        val kept = ProfileStore.markUpdated(ctx, entry.id, System.currentTimeMillis())
        if (!kept) {
            store.delete()
            java.io.File(store.path + ".bak").delete()
        }
    }

    companion object {
        private const val TAG = "CaliboxAutoUpdate"
        private const val JOB_ID = 0xC41B01
        private const val CHECK_INTERVAL_MS = 60L * 60L * 1000L
        private const val CHECK_FLEX_MS = 15L * 60L * 1000L
        private val running = AtomicBoolean(false)

        fun isRunning(): Boolean = running.get()

        /** Schedules or cancels the periodic background check according to saved profiles. */
        fun sync(context: Context) {
            try {
                sync(context, ProfileStore.load(context).hasAutoUpdate())
            } catch (e: Exception) {
                Log.w(TAG, "Failed to sync auto-update schedule: ${e.message}")
            }
        }

        /** Schedules or cancels the periodic background check according to saved profiles. */
        fun syncAsync(context: Context) {
            val app = context.applicationContext
            Thread({
                try {
                    sync(app, ProfileStore.load(app).hasAutoUpdate())
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to sync auto-update schedule: ${e.message}")
                }
            }, "calibox-auto-update-sync").start()
        }

        fun sync(context: Context, enabled: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (!enabled) {
                scheduler.cancel(JOB_ID)
                return
            }
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, ProfileAutoUpdateService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(CHECK_INTERVAL_MS, CHECK_FLEX_MS)
                .setPersisted(true)
                .build()
            scheduler.schedule(job)
        }
    }
}
