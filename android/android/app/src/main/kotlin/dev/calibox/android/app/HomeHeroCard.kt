package dev.calibox.android.app

import android.app.AlertDialog
import android.os.SystemClock
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.View.AccessibilityDelegate
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.calibox.android.R
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import kotlin.math.PI
import kotlin.math.max

internal class HomeHeroCard(private val activity: MainActivity) {
    val view: LinearLayout = Ui.vertical(activity)
    private val statusPill: TextView
    private val stunButton: TextView
    private val countryBadge: TextView
    private val ipText: TextView
    private val typePill: TextView
    private val qualityPill: TextView
    private val uptimeText: TextView
    private val orgText: TextView
    private val detailText: TextView
    private val refreshButton: FrameLayout
    private val refreshIcon: ImageView

    private var startedAtMillis = 0L
    private var activeSession = false
    private var probeGen = 0
    private var lastIpResult: IpInfo.Result? = null
    private var probing = false
    private var lastProbeAt = 0L

    init {
        val a = activity

        val header = Ui.horizontal(a)
        header.addView(
            Ui.icon(a, R.drawable.ic_calibox_status, R.color.app_on_surface_variant, 18f),
            Ui.margins(LinearLayout.LayoutParams(Ui.dp(a, 18f), Ui.dp(a, 18f)), a, 0f, 0f, 6f, 0f)
        )
        val statusLabel = Ui.single(Ui.text(a, a.getString(R.string.home_status_label), 15f, R.color.app_on_surface))
        statusLabel.setTypeface(Typeface.DEFAULT_BOLD)
        header.addView(statusLabel)
        statusPill = pillView(12f)
        header.addView(statusPill, Ui.margins(Ui.wrap(), a, 8f, 0f, 8f, 0f))
        header.addView(View(a), Ui.weight(1f))
        stunButton = pillView(11f)
        stunButton.setBackground(Ui.ripple(a, Ui.rounded(tint(Ui.color(a, R.color.app_surface_variant), 0xC8), Ui.dp(a, 12f).toFloat()), Ui.dp(a, 12f).toFloat()))
        stunButton.setTextColor(Ui.color(a, R.color.app_on_surface_variant))
        stunButton.isClickable = true
        stunButton.isFocusable = true
        Ui.press(stunButton).setOnClickListener { showStunPicker() }
        header.addView(stunButton)
        view.addView(header, Ui.matchWidth())

        val middle = Ui.horizontal(a)
        val left = Ui.horizontal(a)
        countryBadge = Ui.single(Ui.text(a, "—", 15f, R.color.app_on_surface))
        countryBadge.gravity = Gravity.CENTER
        countryBadge.typeface = Typeface.DEFAULT_BOLD
        countryBadge.background = ScallopedDrawable(tint(Ui.color(a, R.color.app_surface_variant), 0xCC), 4, 0.14f, (PI / 4).toFloat())
        val badgeSize = Ui.dp(a, 50f)
        left.addView(countryBadge, Ui.margins(LinearLayout.LayoutParams(badgeSize, badgeSize), a, 0f, 0f, 12f, 0f))

        val ipCol = Ui.vertical(a)
        ipText = Ui.single(Ui.text(a, "—", 20f, R.color.app_on_surface))
        ipText.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        ipText.fontFeatureSettings = "tnum"
        ipText.letterSpacing = -0.02f
        ipText.isClickable = true
        ipText.setOnClickListener { probeIp(true) }
        ipCol.addView(ipText, Ui.matchWidth())

        val tags = Ui.horizontal(a)
        typePill = pillView(11f).also { it.visibility = View.GONE }
        qualityPill = pillView(11f).also { it.visibility = View.GONE }
        tags.addView(typePill)
        tags.addView(qualityPill, Ui.margins(Ui.wrap(), a, 6f, 0f, 0f, 0f))
        ipCol.addView(tags, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        left.addView(ipCol, Ui.weight(1f))
        middle.addView(left, Ui.weight(1f))

        val btnSize = Ui.dp(a, 62f)
        refreshButton = FrameLayout(a)
        val btnShape = ScallopedDrawable(Ui.color(a, R.color.app_primary), 12, 0.06f)
        refreshButton.background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), btnShape, btnShape)
        refreshButton.isClickable = true
        refreshButton.isFocusable = true
        refreshButton.contentDescription = a.getString(R.string.refresh)
        refreshIcon = Ui.icon(a, R.drawable.ic_refresh, R.color.app_on_primary, 26f)
        val iconPx = Ui.dp(a, 26f)
        refreshButton.addView(refreshIcon, FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER))
        Ui.press(refreshButton).setOnClickListener { probeIp(true) }
        middle.addView(refreshButton, Ui.margins(LinearLayout.LayoutParams(btnSize, btnSize), a, 12f, 0f, 0f, 0f))

        view.addView(middle, Ui.margins(Ui.matchWidth(), a, 0f, 16f, 0f, 0f))

        val footer = Ui.horizontal(a)
        val upCol = Ui.vertical(a)
        upCol.addView(Ui.single(Ui.text(a, a.getString(R.string.home_uptime), 12f, R.color.app_on_surface_variant)))
        uptimeText = Ui.single(Ui.text(a, "—", 16f, R.color.app_on_surface)).apply {
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
        }
        upCol.addView(uptimeText, Ui.margins(Ui.matchWidth(), a, 0f, 2f, 0f, 0f))
        footer.addView(upCol, Ui.weight(1f))

        val orgCol = Ui.vertical(a)
        orgCol.addView(Ui.single(Ui.text(a, a.getString(R.string.home_org), 12f, R.color.app_on_surface_variant)))
        orgText = Ui.single(Ui.text(a, "—", 16f, R.color.app_on_surface)).apply { typeface = Typeface.DEFAULT_BOLD }
        orgCol.addView(orgText, Ui.margins(Ui.matchWidth(), a, 0f, 2f, 0f, 0f))
        footer.addView(orgCol, Ui.margins(Ui.weight(1.35f), a, 12f, 0f, 0f, 0f))
        view.addView(footer, Ui.margins(Ui.matchWidth(), a, 0f, 16f, 0f, 0f))

        detailText = Ui.text(a, "", 12f, R.color.app_on_surface_variant).also { it.visibility = View.GONE }
        view.addView(detailText, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))

        updateStunButton()
        setStatus(a.getString(R.string.home_checking), R.color.app_on_surface_variant, null)
    }

    private fun pillView(sp: Float): TextView = Ui.single(Ui.text(activity, "", sp, R.color.app_on_surface_variant)).apply {
        typeface = Typeface.DEFAULT_BOLD
        setPadding(Ui.dp(activity, 10f), Ui.dp(activity, 4f), Ui.dp(activity, 10f), Ui.dp(activity, 4f))
    }

    private fun tint(color: Int, alpha: Int = 0x26): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    fun selectedStun(): Stun.Server = Stun.parseServer(Prefs.get(activity).getString(Prefs.STUN_SERVER, null))

    fun selectStun(spec: String) {
        val server = Stun.parseServer(spec)
        val saved = if (Stun.SERVERS.any { it.name == server.name && it.host == server.host && it.port == server.port }) server.name
        else "${server.host}:${server.port}"
        Prefs.get(activity).edit().putString(Prefs.STUN_SERVER, saved).apply()
        updateStunButton()
        activity.toast(activity.getString(R.string.home_stun_selected, server.name))
        probeIp(true)
    }

    private fun updateStunButton() {
        val name = selectedStun().name
        val label = if (name.length > 14) name.take(12) + "…" else name
        stunButton.text = "STUN · $label ▾"
    }

    fun setStatus(label: String, colorRes: Int, detail: String?) {
        val c = Ui.color(activity, colorRes)
        val next = "● $label"
        if (statusPill.isLaidOut && !next.contentEquals(statusPill.text)) {
            statusPill.animate().cancel()
            statusPill.alpha = 0.2f
            statusPill.scaleX = 0.92f
            statusPill.scaleY = 0.92f
            statusPill.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.SLOW)
                .setInterpolator(Motion.SPRING).start()
        }
        statusPill.text = next
        statusPill.setTextColor(c)
        statusPill.background = Ui.rounded(tint(c, 0x26), Ui.dp(activity, 14f).toFloat())
        detailText.text = detail.orEmpty()
        detailText.visibility = if (detail.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    fun setStartedAt(millis: Long, active: Boolean) {
        activeSession = active
        if (!active) {
            startedAtMillis = 0L
            uptimeText.text = "—"
            return
        }
        if (millis > 0L) startedAtMillis = millis
        else if (startedAtMillis == 0L) startedAtMillis = System.currentTimeMillis()
        tickUptime()
    }

    fun tickUptime() {
        if (!activeSession || startedAtMillis <= 0L) { uptimeText.text = "—"; return }
        val sec = max(0L, (System.currentTimeMillis() - startedAtMillis) / 1000L)
        uptimeText.text = String.format("%02d:%02d:%02d", sec / 3600L, (sec % 3600L) / 60L, sec % 60L)
    }

    fun probeIfStale(maxAgeMs: Long = 30_000L) {
        if (probing) return
        val now = SystemClock.elapsedRealtime()
        if (lastIpResult == null || lastProbeAt == 0L || now - lastProbeAt >= maxAgeMs) probeIp(true)
    }

    fun probeIp(force: Boolean = false) {
        if (!force && (probing || lastIpResult != null)) return
        probing = true
        val gen = ++probeGen
        val server = selectedStun()
        refreshButton.alpha = 0.72f
        refreshIcon.animate().cancel()
        refreshIcon.rotation = 0f
        turnWhileProbing(gen)
        if (force || lastIpResult == null) ipText.text = activity.getString(R.string.home_ip_probing)
        activity.async<IpInfo.Result?>(Work {
            IpInfo.probe(activity, server)
        }, Done { result: IpInfo.Result? ->
            if (gen != probeGen) return@Done
            probing = false
            lastProbeAt = SystemClock.elapsedRealtime()
            refreshButton.alpha = 1f
            lastIpResult = result
            renderIp(result)
        }, Done { _: Exception ->
            if (gen != probeGen) return@Done
            probing = false
            lastProbeAt = SystemClock.elapsedRealtime()
            refreshButton.alpha = 1f
            if (lastIpResult == null) renderIp(null) else renderIp(lastIpResult)
        })
    }

    /** One turn after another until the answer is there; the last one is finished. */
    private fun turnWhileProbing(gen: Int) {
        if (!Motion.enabled || !refreshIcon.isAttachedToWindow) return
        refreshIcon.rotation = 0f
        refreshIcon.animate().rotation(360f).setDuration(700L).setInterpolator(LinearInterpolator())
            .withEndAction { if (probing && gen == probeGen) turnWhileProbing(gen) }.start()
    }

    private fun renderIp(result: IpInfo.Result?) {
        val a = activity
        if (result == null) {
            countryBadge.text = "—"
            ipText.text = a.getString(R.string.home_ip_unavailable)
            typePill.visibility = View.GONE
            qualityPill.visibility = View.GONE
            orgText.text = "—"
            return
        }
        countryBadge.text = result.countryCode ?: "—"
        ipText.text = result.ip
        orgText.text = result.org ?: "—"
        val typeText = when (result.type) {
            IpInfo.Type.RESIDENTIAL -> a.getString(R.string.home_ip_type_residential)
            IpInfo.Type.BUSINESS -> a.getString(R.string.home_ip_type_business)
            IpInfo.Type.MOBILE -> a.getString(R.string.home_ip_type_mobile)
            IpInfo.Type.UNKNOWN -> null
        }
        if (typeText != null) {
            typePill.text = typeText
            typePill.setTextColor(Ui.color(a, R.color.app_on_surface_variant))
            typePill.background = Ui.rounded(tint(Ui.color(a, R.color.app_surface_variant), 0xDD), Ui.dp(a, 10f).toFloat())
            typePill.visibility = View.VISIBLE
        } else typePill.visibility = View.GONE

        val qual = when (result.quality) {
            IpInfo.Quality.GOOD -> R.string.home_ip_quality_good to R.color.app_good
            IpInfo.Quality.FAIR -> R.string.home_ip_quality_fair to R.color.app_warn
            IpInfo.Quality.RISK -> R.string.home_ip_quality_risk to R.color.app_error
            IpInfo.Quality.UNKNOWN -> null
        }
        if (qual != null) {
            val c = Ui.color(a, qual.second)
            qualityPill.text = a.getString(qual.first)
            qualityPill.setTextColor(c)
            qualityPill.background = Ui.rounded(tint(c, 0x26), Ui.dp(a, 10f).toFloat())
            qualityPill.visibility = View.VISIBLE
        } else qualityPill.visibility = View.GONE
    }

    private fun showStunPicker() {
        val a = activity
        val current = selectedStun()
        val isPreset = Stun.SERVERS.any { it.name == current.name && it.host == current.host && it.port == current.port }
        val container = Ui.vertical(a)
        val pad = Ui.dp(a, 20f)
        container.setPadding(pad, Ui.dp(a, 12f), pad, Ui.dp(a, 4f))

        val values = Stun.SERVERS.map { it.name }.toTypedArray()
        val labels = Stun.SERVERS.map { "${it.name} (${it.host}:${it.port})" }.toTypedArray()
        var dialog: AlertDialog? = null
        val list = Ui.choices(a, values, labels, if (isPreset) current.name else null) { picked ->
            if (!picked.isNullOrBlank()) {
                selectStun(picked)
                dialog?.dismiss()
            }
        }
        container.addView(list, Ui.matchWidth())
        container.addView(Ui.label(a, a.getString(R.string.home_stun_custom)), Ui.margins(Ui.matchWidth(), a, 0f, 12f, 0f, 4f))
        val input = Ui.input(a, a.getString(R.string.home_stun_custom_hint), false)
        if (!isPreset) input.setText("${current.host}:${current.port}")
        container.addView(input, Ui.matchWidth())

        dialog = AlertDialog.Builder(a)
            .setTitle(R.string.home_stun_picker_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isNotEmpty()) selectStun(raw)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        activity.track(dialog, null)
        dialog.show()
    }

}
