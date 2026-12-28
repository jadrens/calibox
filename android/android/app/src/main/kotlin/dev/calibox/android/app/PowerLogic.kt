package dev.calibox.android.app

import org.json.JSONObject
import java.util.Locale

internal object PowerLogic {
    const val TRAFFIC_GLIDE_MS = 300L
    const val CAPTURE_POLL_ACTIVE_MS = 1200L
    const val CAPTURE_POLL_IDLE_MS = 5000L

    fun shouldAnimateTraffic(
        down: LongArray,
        up: LongArray,
        count: Int,
        newDown: Long,
        newUp: Long
    ): Boolean {
        if (count <= 0) return false
        for (i in 0 until count) {
            if (down[i] != newDown || up[i] != newUp) return true
        }
        return false
    }

    fun heatmapCellIndex(dayIndex: Int, hour: Int, dayCount: Int): Int {
        if (dayIndex !in 0 until dayCount || hour !in 0 until 24) return -1
        return dayIndex * 24 + hour
    }

    fun shouldPollDeployerStatus(isVpn: Boolean, busy: Boolean, hasStatus: Boolean): Boolean =
        !busy && hasStatus && isVpn

    fun shouldRefreshRootStatusOnCoreChange(
        isVpn: Boolean,
        busy: Boolean,
        previousCoreLoaded: Boolean,
        nextCoreLoaded: Boolean
    ): Boolean = !isVpn && !busy && previousCoreLoaded != nextCoreLoaded

    fun shouldFetchCaptureRequests(captureEnabled: Boolean): Boolean = captureEnabled

    fun capturePollDelayMs(captureEnabled: Boolean): Long =
        if (captureEnabled) CAPTURE_POLL_ACTIVE_MS else CAPTURE_POLL_IDLE_MS

    fun hasCaptureRequestsChanged(previousBody: String?, nextBody: String): Boolean =
        previousBody == null || previousBody != nextBody

    fun hasStatsStateChanged(previous: Any?, next: Any): Boolean =
        previous == null || previous != next

    fun jsStringLiteral(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '<' -> sb.append("\\u003c")
                '>' -> sb.append("\\u003e")
                '&' -> sb.append("\\u0026")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun buildPanelInjectionScript(baseUrl: String, secret: String): String {
        val payload = JSONObject()
            .put("baseURL", baseUrl)
            .put("secret", secret)
            .toString()
        val quoted = jsStringLiteral(payload)
        return """
            (function() {
              try {
                var key = 'calibox.dashboard';
                var cur = JSON.parse(localStorage.getItem(key) || '{}');
                var list = Array.isArray(cur.clashAPIConfigs) ? cur.clashAPIConfigs : [];
                var next = JSON.parse($quoted);
                var idx = list.findIndex(function(x) { return x && x.baseURL === next.baseURL; });
                var prev = idx >= 0 ? list[idx] : null;
                var changed = !prev || prev.secret !== next.secret || cur.selectedClashAPIConfigIndex !== idx;
                var entry = { baseURL: next.baseURL, secret: next.secret, addedAt: (prev && prev.addedAt) ? prev.addedAt : Date.now() };
                if (idx >= 0) { list[idx] = entry; } else { list.push(entry); idx = list.length - 1; }
                cur.clashAPIConfigs = list;
                cur.selectedClashAPIConfigIndex = idx;
                localStorage.setItem(key, JSON.stringify(cur));
                return changed;
              } catch (e) {
                return false;
              }
            })();
        """.trimIndent()
    }

    fun buildPanelBootstrapHtml(baseUrl: String, secret: String, targetUrl: String): String {
        val inject = buildPanelInjectionScript(baseUrl, secret)
        val quotedUrl = jsStringLiteral(targetUrl)
        return "<!doctype html><html><head><meta charset=\"utf-8\"><script>$inject\nwindow.location.replace($quotedUrl);</script></head><body></body></html>"
    }
}
