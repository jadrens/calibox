package dev.calibox.android.app

import android.app.AlertDialog
import android.text.InputType
import android.widget.ScrollView
import dev.calibox.android.R
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.TabStrip
import org.json.JSONObject

/** A routing rule kept in route.db and applied at once, without touching the profile.  */
internal class RouteRule(
    val id: Long, val rule: String, val enabled: Boolean, val priority: Int, val slot: String,
    val note: String, val inactive: String?
)

/** Adds or edits a [RouteRule]; stays open when the core rejects it, so nothing typed is lost.  */
internal object RouteRuleDialog {
    fun show(a: MainActivity, existing: RouteRule?, slots: List<String>, changed: Runnable) {
        val column = Ui.vertical(a)
        val pad = Ui.dp(a, 20f)
        column.setPadding(pad, Ui.dp(a, 4f), pad, Ui.dp(a, 8f))
        existing?.inactive?.let {
            column.addView(Ui.text(a, a.getString(R.string.route_inactive_reason, it), 12f, R.color.app_warn))
        }
        column.addView(Ui.label(a, a.getString(R.string.route_rule)))
        val rule = Ui.input(a, "DOMAIN-SUFFIX,example.com,PROXY", false)
        rule.setText(existing?.rule ?: "")
        column.addView(rule, Ui.matchWidth())
        column.addView(Ui.label(a, a.getString(R.string.route_slot)))
        var slot = existing?.slot ?: if (slots.isEmpty() || "default" in slots) "default" else slots[0]
        val choices = (slots + slot).distinct().toTypedArray<String?>()
        val strip = TabStrip(a).options(choices, choices).listener { value -> slot = value!! }
        strip.select(slot)
        column.addView(strip, Ui.matchWidth())
        column.addView(Ui.label(a, a.getString(R.string.route_priority)))
        val priority = Ui.input(a, "100", true)
        priority.setInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED)
        priority.setText((existing?.priority ?: 100).toString())
        column.addView(priority, Ui.matchWidth())
        column.addView(Ui.label(a, a.getString(R.string.route_note)))
        val note = Ui.input(a, "", false)
        note.setInputType(InputType.TYPE_CLASS_TEXT)
        note.setText(existing?.note ?: "")
        column.addView(note, Ui.matchWidth())
        val enabled = Ui.switchRow(a, a.getString(R.string.route_enabled))
        enabled.setChecked(existing?.enabled ?: true)
        column.addView(enabled, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        val scroll = ScrollView(a)
        scroll.addView(column)
        val builder = AlertDialog.Builder(a)
            .setTitle(if (existing == null) R.string.route_add else R.string.route_edit)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
        if (existing != null) builder.setNeutralButton(R.string.route_delete, null)
        val dialog = builder.create()
        a.track(dialog, null)
        dialog.show()

        fun send(method: String, body: String?, done: Int) {
            val api = a.api()
            val path = "/route/rules" + if (existing == null) "" else "/" + existing.id
            for (button in intArrayOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL)) {
                dialog.getButton(button)?.setEnabled(false)
            }
            a.async<Boolean>(Work {
                api.send(method, path, body)
                true
            }, Done { _: Boolean ->
                dialog.dismiss()
                a.toast(a.getString(done))
                changed.run()
            }, Done { e: Exception ->
                for (button in intArrayOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL)) {
                    dialog.getButton(button)?.setEnabled(true)
                }
                a.showErrorOrToast(a.getString(R.string.route_failed, MainActivity.message(e)))
            })
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text = rule.getText().toString().trim()
            if (text.isEmpty()) {
                rule.setError(a.getString(R.string.route_rule_required))
                return@setOnClickListener
            }
            val body = JSONObject().put("rule", text).put("slot", slot)
                .put("priority", priority.getText().toString().trim().toIntOrNull() ?: 100)
                .put("enabled", enabled.isChecked())
                // The core reads null as "unchanged"; an empty note clears it.
                .put("note", note.getText().toString().trim())
            send(if (existing == null) "POST" else "PATCH", body.toString(), R.string.route_saved)
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { send("DELETE", null, R.string.route_deleted) }
    }
}
