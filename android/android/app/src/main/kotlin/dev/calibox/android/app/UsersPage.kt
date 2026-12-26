package dev.calibox.android.app

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import dev.calibox.android.R
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.QueryListener
import dev.calibox.android.app.Ui.SearchBar
import org.json.JSONObject
import kotlin.math.min

/** Traffic, sessions and quota of the accounts on the core's inbounds.  */
internal class UsersPage(activity: MainActivity) : Page(activity) {
    private class User(
        val name: String, val id: String, val upload: Long, val download: Long,
        val limit: Long?, val remaining: Long?, val active: Int
    )

    private var users: List<User> = emptyList()
    private var visible: List<User> = emptyList()
    private var query = ""
    private var summary: LinearLayout? = null
    private var sessions: TextView? = null
    private var upload: TextView? = null
    private var download: TextView? = null
    private var empty: TextView? = null
    private val adapter = Adapter()
    private var version = 0
    private val poll = Runnable { load() }

    override fun title(): String? = activity.getString(R.string.nav_users)

    override fun icon(): Int = R.drawable.ic_users

    override fun build(): View {
        val a = activity
        val column = Ui.vertical(a)
        val search = SearchBar(a, a.getString(R.string.users_filter)).listener(QueryListener { text ->
            query = text.trim()
            apply()
        })
        column.addView(search, Ui.margins(Ui.matchWidth(), a, 16f, 4f, 16f, 8f))
        summary = Ui.horizontal(a)
        sessions = total(R.string.users_sessions, 0f)
        upload = total(R.string.users_upload, 8f)
        download = total(R.string.users_download, 8f)
        summary!!.setVisibility(View.GONE)
        column.addView(summary, Ui.margins(Ui.matchWidth(), a, 16f, 0f, 16f, 4f))
        empty = Ui.text(a, a.getString(R.string.loading), 14f, R.color.app_on_surface_variant)
        empty!!.setGravity(Gravity.CENTER)
        empty!!.setPadding(Ui.dp(a, 24f), Ui.dp(a, 48f), Ui.dp(a, 24f), 0)
        column.addView(empty, Ui.matchWidth())
        val list = ListView(a)
        list.setDivider(null)
        list.setSelector(android.R.color.transparent)
        val pad = Ui.dp(a, 16f)
        list.setPadding(pad, 0, pad, pad)
        a.floatAbove(list)
        list.setAdapter(adapter)
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return column
    }

    private fun total(label: Int, left: Float): TextView {
        val a = activity
        val box = Ui.vertical(a)
        val pad = Ui.dp(a, 12f)
        box.setPadding(pad, Ui.dp(a, 10f), pad, Ui.dp(a, 10f))
        box.setBackground(Ui.surface(a))
        box.addView(Ui.single(Ui.text(a, a.getString(label), 11f, R.color.app_on_surface_variant)))
        val value = Ui.single(Ui.mono(a, "—", 15f))
        value.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        box.addView(value)
        summary!!.addView(box, Ui.margins(Ui.weight(1f), a, left, 0f, 0f, 0f))
        return value
    }

    override fun addActions(bar: LinearLayout) {
        val refresh = Ui.iconButton(activity, R.drawable.ic_refresh, activity.getString(R.string.refresh))
        refresh.setOnClickListener { load() }
        bar.addView(refresh)
    }

    override fun onShow() = load()

    override fun onHide() {
        version++
        activity.main.removeCallbacks(poll)
    }

    override fun onEndpointChanged() {
        version++
        users = emptyList()
        if (activity.isActive(this)) load()
    }

    private fun load() {
        activity.main.removeCallbacks(poll)
        val current = ++version
        val api = activity.api()
        activity.async<List<User>>(Work { parse(api.json("/users")) }, Done { value ->
            if (current != version) return@Done
            users = value
            apply()
            activity.main.postDelayed(poll, 3000)
        }, Done { e: Exception ->
            if (current != version) return@Done
            users = emptyList()
            apply()
            empty?.setText(activity.getString(R.string.users_read_failed, MainActivity.message(e)))
            activity.main.postDelayed(poll, 3000)
        })
    }

    private fun apply() {
        visible = users.filter { it.name.contains(query, ignoreCase = true) || it.id.contains(query, ignoreCase = true) }
            .sortedBy { it.name.lowercase() }
        summary?.setVisibility(if (visible.isEmpty()) View.GONE else View.VISIBLE)
        sessions?.setText(visible.sumOf { it.active }.toString())
        upload?.setText(Ui.bytes(visible.sumOf { it.upload }))
        download?.setText(Ui.bytes(visible.sumOf { it.download }))
        empty?.setVisibility(if (visible.isEmpty()) View.VISIBLE else View.GONE)
        empty?.setText(if (users.isEmpty()) R.string.users_none else R.string.users_no_match)
        adapter.notifyDataSetChanged()
    }

    private class Holder(
        val name: TextView, val id: TextView, val active: TextView, val traffic: TextView,
        val quota: TextView, val bar: LinearLayout, val fill: View, val rest: View
    )

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = visible.size
        override fun getItem(position: Int): Any = visible[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun isEnabled(position: Int): Boolean = false

        private fun create(): View {
            val a = activity
            val outer = Ui.vertical(a)
            outer.setPadding(0, Ui.dp(a, 4f), 0, Ui.dp(a, 4f))
            val card = Ui.vertical(a)
            val pad = Ui.dp(a, 14f)
            card.setPadding(pad, Ui.dp(a, 12f), pad, Ui.dp(a, 14f))
            card.setBackground(Ui.surface(a))
            val top = Ui.horizontal(a)
            val name = Ui.single(Ui.title(a, ""))
            top.addView(name, Ui.weight(1f))
            val active = Ui.chip(
                a, "", Ui.color(a, R.color.app_on_secondary_container), Ui.color(a, R.color.app_secondary_container)
            )
            top.addView(active, Ui.margins(Ui.wrap(), a, 8f, 0f, 0f, 0f))
            card.addView(top, Ui.matchWidth())
            val id = Ui.single(Ui.mono(a, "", 11f))
            id.setTextColor(Ui.color(a, R.color.app_on_surface_variant))
            card.addView(id)
            val traffic = Ui.mono(a, "", 13f)
            card.addView(traffic, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
            val quota = Ui.text(a, "", 12f, R.color.app_on_surface_variant)
            card.addView(quota, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
            val bar = Ui.horizontal(a)
            bar.setBackground(Ui.rounded(Ui.color(a, R.color.app_surface_variant), Ui.dp(a, 3f).toFloat()))
            val fill = View(a)
            val rest = View(a)
            bar.addView(fill, LinearLayout.LayoutParams(0, Ui.dp(a, 6f), 0f))
            bar.addView(rest, LinearLayout.LayoutParams(0, Ui.dp(a, 6f), 1f))
            card.addView(bar, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
            outer.addView(card, Ui.matchWidth())
            outer.setTag(Holder(name, id, active, traffic, quota, bar, fill, rest))
            return outer
        }

        override fun getView(position: Int, convert: View?, parent: ViewGroup?): View {
            val a = activity
            val user = visible[position]
            val row = convert ?: create()
            val h = row.getTag() as Holder
            h.name.setText(user.name)
            h.id.setText(a.getString(R.string.users_id, user.id))
            h.id.setVisibility(if (user.id.isEmpty()) View.GONE else View.VISIBLE)
            h.active.setText(a.getString(R.string.users_active, user.active))
            h.traffic.setText(a.getString(R.string.users_traffic, Ui.bytes(user.upload), Ui.bytes(user.download)))
            val limit = user.limit
            if (limit == null) {
                h.quota.setText(R.string.users_unlimited)
                h.bar.setVisibility(View.GONE)
                return row
            }
            val used = user.upload + user.download
            val share = if (limit > 0) min(1f, used.toFloat() / limit) else 1f
            val left = user.remaining ?: (limit - used)
            h.quota.setText(a.getString(R.string.users_quota, Ui.bytes(used), Ui.bytes(limit), Ui.bytes(left)))
            h.bar.setVisibility(View.VISIBLE)
            (h.fill.getLayoutParams() as LinearLayout.LayoutParams).weight = share
            (h.rest.getLayoutParams() as LinearLayout.LayoutParams).weight = 1f - share
            val color = if (share >= 0.9f) R.color.app_error else R.color.app_primary
            h.fill.setBackground(Ui.rounded(Ui.color(a, color), Ui.dp(a, 3f).toFloat()))
            h.bar.requestLayout()
            return row
        }
    }

    companion object {
        private fun parse(json: JSONObject): List<User> {
            val map = json.optJSONObject("users") ?: return emptyList()
            val result = ArrayList<User>()
            for (key in map.keys()) {
                val value = map.optJSONObject(key) ?: continue
                result.add(
                    User(
                        value.optString("name", key), if (value.isNull("id")) "" else value.optString("id"),
                        value.optLong("upload"), value.optLong("download"),
                        if (value.isNull("limit")) null else value.optLong("limit"),
                        if (value.isNull("remaining")) null else value.optLong("remaining"), value.optInt("active")
                    )
                )
            }
            return result
        }
    }
}
