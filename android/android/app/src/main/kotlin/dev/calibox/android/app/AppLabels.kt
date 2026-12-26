package dev.calibox.android.app

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Resolves Android UIDs and process/package strings reported by calibox-core into human-readable
 * app labels and asynchronously decoded application icons for CapturePage and StatsPage.
 */
internal object AppLabels {
    internal data class ResolvedApp(
        val key: String,
        val label: String,
        val packageName: String?,
        val uid: Int
    )

    private val metaCache = ConcurrentHashMap<String, ResolvedApp>()
    private val iconCache = LruCache<String, Drawable>(160)
    private val iconExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "calibox-app-icons").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    fun resolve(context: Context, rawProcess: String?, uid: Int): ResolvedApp {
        val cleanProc = (rawProcess ?: "").trim()
        val cacheKey = "$cleanProc#$uid"
        metaCache[cacheKey]?.let { return it }

        val pm = context.packageManager
        var pkgCandidate: String? = null
        var label: String? = null

        // Strip ":process_suffix" from Android sub-process names like "com.example.app:push"
        if (cleanProc.isNotEmpty() && !cleanProc.startsWith("uid:")) {
            val base = cleanProc.substringBefore(':').substringAfterLast('/')
            if (base.contains('.')) {
                try {
                    val info = pm.getApplicationInfo(base, 0)
                    pkgCandidate = info.packageName
                    label = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
                } catch (_: PackageManager.NameNotFoundException) {
                } catch (_: RuntimeException) {
                }
            }
        }

        val effectiveUid = if (uid >= 0) {
            uid
        } else if (cleanProc.startsWith("uid:")) {
            cleanProc.removePrefix("uid:").toIntOrNull() ?: -1
        } else {
            -1
        }

        if (pkgCandidate == null && effectiveUid >= 10000) {
            try {
                val pkgs = pm.getPackagesForUid(effectiveUid)
                if (!pkgs.isNullOrEmpty()) {
                    val primary = pkgs[0]
                    val info = pm.getApplicationInfo(primary, 0)
                    pkgCandidate = info.packageName
                    label = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
                }
            } catch (_: PackageManager.NameNotFoundException) {
            } catch (_: RuntimeException) {
            }
        }

        if (label == null) {
            label = when {
                effectiveUid == 0 -> "root (UID 0)"
                effectiveUid == 1000 -> "Android System"
                effectiveUid == 1051 -> "netd"
                effectiveUid == 1052 -> "dnsmasq"
                cleanProc.isNotEmpty() -> cleanProc
                effectiveUid > 0 -> "UID $effectiveUid"
                else -> "System / Unknown"
            }
        }

        val canonicalKey = pkgCandidate
            ?: cleanProc.takeIf { it.isNotEmpty() }
            ?: if (effectiveUid >= 0) "uid:$effectiveUid" else "unknown"

        val resolved = ResolvedApp(
            key = canonicalKey,
            label = label!!,
            packageName = pkgCandidate,
            uid = effectiveUid
        )
        metaCache[cacheKey] = resolved
        return resolved
    }

    fun bindIcon(
        context: Context,
        target: ImageView,
        packageName: String?,
        fallbackDrawableRes: Int,
        fallbackColorRes: Int
    ) {
        if (packageName.isNullOrEmpty()) {
            target.tag = null
            target.setImageResource(fallbackDrawableRes)
            target.imageTintList = ColorStateList.valueOf(Ui.color(context, fallbackColorRes))
            return
        }
        val cached = iconCache.get(packageName)
        if (cached != null) {
            target.tag = packageName
            target.imageTintList = null
            target.setImageDrawable(cached)
            return
        }
        target.tag = packageName
        target.setImageResource(fallbackDrawableRes)
        target.imageTintList = ColorStateList.valueOf(Ui.color(context, fallbackColorRes))
        val appCtx = context.applicationContext
        iconExecutor.execute {
            val loaded = try {
                appCtx.packageManager.getApplicationIcon(packageName)
            } catch (_: Exception) {
                null
            }
            if (loaded != null) {
                iconCache.put(packageName, loaded)
                mainHandler.post {
                    if (target.tag == packageName) {
                        target.imageTintList = null
                        target.setImageDrawable(loaded)
                    }
                }
            }
        }
    }
}
