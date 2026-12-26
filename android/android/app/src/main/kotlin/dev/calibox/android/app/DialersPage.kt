package dev.calibox.android.app

import android.app.AlertDialog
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
import dev.calibox.android.app.Ui.SegmentListener
import dev.calibox.android.app.Ui.TabStrip
import org.json.JSONArray
import org.json.JSONObject

/** The hop each outbound dials through, changeable while the core runs.  */
internal class DialersPage(activity: MainActivity) : Page(activity) {
    private var items: List<Dialers.Item> = emptyList()
    private var visible: List<Dialers.Item> = emptyList()
    private var names: List<String> = emptyList()
    private var view: String? = Dialers.ALL
    private var query = ""
    private var tabs: TabStrip? = null
    private var empty: TextView? = null
    private val adapter = Adapter()
    private var version = 0
    private var busy = false

    override fun title(): String? = activity.getString(R.string.nav_dialers)

    override fun icon(): Int = R.drawable.ic_link

    override fun build(): View {
        val a = activity
        val column = Ui.vertical(a)
        val search = SearchBar(a, a.getString(R.string.dialer_filter)).listener(QueryListener { text ->
            query = text
            apply()
        })
        column.addView(search, Ui.margins(Ui.matchWidth(), a, 16f, 4f, 16f, 8f))
        tabs = TabStrip(a).listener(SegmentListener { value ->
            view = value
            apply()
        })
        tabs!!.setPadding(Ui.dp(a, 16f), 0, Ui.dp(a, 16f), 0)
        column.addView(tabs, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 6f))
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
        bindTabs()
        return column
    }

    override fun addActions(bar: LinearLayout) {
        val overridden = items.filter { it.overridden }.map { it.name }
        if (overridden.isNotEmpty()) {
            val reset = Ui.button(activity, activity.getString(R.string.dialer_reset_all), false)
            reset.setMinHeight(Ui.dp(activity, 36f))
            reset.setOnClickListener { change(overridden, null) }
            bar.addView(reset)
        }
        val refresh = Ui.iconButton(activity, R.drawable.ic_refresh, activity.getString(R.string.refresh))
        refresh.setOnClickListener { load() }
        bar.addView(refresh)
    }

    override fun onShow() = load()

    override fun onEndpointChanged() {
        version++
        items = emptyList()
        if (activity.isActive(this)) load()
    }

    private fun load() {
        val current = ++version
        val api = activity.api()
        activity.async<List<Dialers.Item>>(Work { parse(api.json("/dialers")) }, Done { value ->
            if (current != version) return@Done
            show(value, null)
        }, Done { e: Exception ->
            if (current != version) return@Done
            show(emptyList(), activity.getString(R.string.dialer_read_failed, MainActivity.message(e)))
        })
    }

    private fun show(value: List<Dialers.Item>, error: String?) {
        items = value
        names = value.map { it.name }.sorted()
        bindTabs()
        apply()
        if (error != null) empty?.setText(error)
        if (activity.isActive(this)) activity.refreshDashboardChrome()
    }

    private fun bindTabs() {
        val a = activity
        tabs?.options(
            arrayOf(Dialers.ALL, Dialers.CHAINED, Dialers.OVERRIDDEN),
            arrayOf(
                a.getString(R.string.dialer_all, items.size),
                a.getString(R.string.dialer_chained_count, items.count { it.chained }),
                a.getString(R.string.dialer_overridden_count, items.count { it.overridden })
            )
        )?.select(view)
    }

    private fun apply() {
        visible = Dialers.visible(items, view, query)
        empty?.setVisibility(if (visible.isEmpty()) View.VISIBLE else View.GONE)
        empty?.setText(if (items.isEmpty()) R.string.dialer_none else R.string.dialer_no_match)
        adapter.notifyDataSetChanged()
    }

    /** Sets the hop of these outbounds; null goes back to the profile's own.  */
    private fun change(targets: List<String>, choice: String?) {
        if (busy) return
        busy = true
        val api = activity.api()
        activity.async<Boolean>(Work {
            for (name in targets) {
                val path = "/dialers/" + Controller.encode(name)
                if (choice == null) api.send("DELETE", path, null)
                else api.send("PUT", path, JSONObject().put("name", choice).toString())
            }
            true
        }, Done { _: Boolean ->
            busy = false
            if (choice != null) activity.toast(activity.getString(R.string.dialer_set, targets[0], choice))
            else activity.toast(activity.getString(R.string.dialer_reset_done))
            load()
        }, Done { e: Exception ->
            busy = false
            activity.showErrorOrToast(activity.getString(R.string.dialer_set_failed, MainActivity.message(e)))
            load()
        })
    }

    private fun pick(item: Dialers.Item) {
        val a = activity
        // Groups first: picking one follows whatever it selects later.
        val rows = item.groups.map { it.name to "${it.name}  →  ${it.now}" } +
                item.choices(names).map { it to it }
        var shown = rows
        val column = Ui.vertical(a)
        val pad = Ui.dp(a, 20f)
        column.setPadding(pad, Ui.dp(a, 8f), pad, 0)
        val labels = ArrayAdapter<String>(a, android.R.layout.simple_list_item_single_choice)
        val list = ListView(a)
        list.setChoiceMode(ListView.CHOICE_MODE_SINGLE)
        list.setDivider(null)
        list.setAdapter(labels)
        fun fill(text: String) {
            shown = rows.filter { it.second.contains(text.trim(), ignoreCase = true) }
            labels.clear()
            labels.addAll(shown.map { it.second })
            list.clearChoices()
            val chosen = shown.indexOfFirst { it.first == item.selected }
            if (chosen >= 0) list.setItemChecked(chosen, true)
        }
        fill("")
        column.addView(SearchBar(a, a.getString(R.string.dialer_filter_hops)).listener(QueryListener { fill(it) }), Ui.matchWidth())
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 360f)))
        val dialog = AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.dialer_pick_title, item.name))
            .setView(column)
            .setNegativeButton(R.string.cancel, null)
            .create()
        list.setOnItemClickListener { _, _, position, _ ->
            val choice = shown[position].first
            dialog.dismiss()
            if (choice != item.selected || !item.overridden) change(listOf(item.name), choice)
        }
        a.track(dialog, null)
        dialog.show()
    }

    private class Holder(
        val name: TextView, val badge: TextView, val locked: TextView, val chain: TextView,
        val default: TextView, val reset: ImageView, val card: LinearLayout
    )

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = visible.size
        override fun getItem(position: Int): Any = visible[position]
        override fun getItemId(position: Int): Long = position.toLong()

        private fun create(): View {
            val a = activity
            val outer = Ui.vertical(a)
            outer.setPadding(0, Ui.dp(a, 4f), 0, Ui.dp(a, 4f))
            val card = Ui.horizontal(a)
            card.setPadding(Ui.dp(a, 14f), Ui.dp(a, 12f), Ui.dp(a, 6f), Ui.dp(a, 12f))
            val texts = Ui.vertical(a)
            val top = Ui.horizontal(a)
            val name = Ui.single(Ui.text(a, "", 14f, R.color.app_on_surface))
            name.setTypeface(Typeface.DEFAULT_BOLD)
            top.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val badge = Ui.chip(
                a, "", Ui.color(a, R.color.app_on_secondary_container), Ui.color(a, R.color.app_secondary_container)
            )
            top.addView(badge, Ui.margins(Ui.wrap(), a, 8f, 0f, 0f, 0f))
            val locked = Ui.chip(
                a, a.getString(R.string.dialer_locked), Ui.color(a, R.color.app_on_surface_variant),
                Ui.color(a, R.color.app_badge)
            )
            top.addView(locked, Ui.margins(Ui.wrap(), a, 8f, 0f, 0f, 0f))
            texts.addView(top, Ui.matchWidth())
            val chain = Ui.text(a, "", 12f, R.color.app_on_surface_variant)
            texts.addView(chain, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))
            val default = Ui.text(a, "", 11f, R.color.app_on_surface_variant)
            texts.addView(default, Ui.margins(Ui.matchWidth(), a, 0f, 2f, 0f, 0f))
            card.addView(texts, Ui.weight(1f))
            val reset = Ui.iconButton(a, R.drawable.ic_close, a.getString(R.string.dialer_reset))
            // Focusable children would take the row's clicks in a ListView.
            reset.setFocusable(false)
            card.addView(reset)
            outer.addView(card, Ui.matchWidth())
            outer.setTag(Holder(name, badge, locked, chain, default, reset, card))
            return outer
        }

        override fun getView(position: Int, convert: View?, parent: ViewGroup?): View {
            val a = activity
            val item = visible[position]
            val row = convert ?: create()
            val h = row.getTag() as Holder
            val editable = item.editable(names)
            h.name.setText(item.name)
            h.badge.setVisibility(if (item.overridden || item.chained) View.VISIBLE else View.GONE)
            h.badge.setText(if (item.overridden) R.string.dialer_overridden else R.string.dialer_chained)
            h.locked.setVisibility(if (editable) View.GONE else View.VISIBLE)
            h.chain.setText(a.getString(R.string.dialer_chain, item.hop(), item.name))
            h.chain.setTextColor(
                Ui.color(a, if (item.chained) R.color.app_primary else R.color.app_on_surface_variant)
            )
            h.default.setVisibility(if (item.overridden) View.VISIBLE else View.GONE)
            h.default.setText(a.getString(R.string.dialer_default, item.default))
            h.reset.setVisibility(if (item.overridden) View.VISIBLE else View.GONE)
            h.reset.setOnClickListener { change(listOf(item.name), null) }
            // The reset button brings its own inset.
            h.card.setPadding(
                Ui.dp(a, 14f), Ui.dp(a, 12f), Ui.dp(a, if (item.overridden) 6f else 14f), Ui.dp(a, 12f)
            )
            h.card.setBackground(Ui.surface(a))
            if (editable) {
                Ui.clickable(h.card, Ui.LIST_RADIUS)
                h.card.setOnClickListener { pick(item) }
            } else {
                h.card.setOnClickListener(null)
                h.card.setClickable(false)
            }
            return row
        }
    }

    companion object {
        private fun strings(array: JSONArray?): List<String> =
            if (array == null) emptyList() else (0 until array.length()).map { array.optString(it) }

        private fun parse(json: JSONObject): List<Dialers.Item> {
            val map = json.optJSONObject("dialers") ?: return emptyList()
            val result = ArrayList<Dialers.Item>()
            for (key in map.keys()) {
                val value = map.optJSONObject(key) ?: continue
                val groups = ArrayList<Dialers.Group>()
                val list = value.optJSONArray("groups")
                if (list != null) for (i in 0 until list.length()) {
                    val group = list.optJSONObject(i) ?: continue
                    groups.add(Dialers.Group(group.optString("name"), group.optString("now"), strings(group.optJSONArray("all"))))
                }
                result.add(
                    Dialers.Item(
                        value.optString("name", key), value.optString("default"),
                        // optString turns a JSON null into the text "null".
                        if (value.isNull("override")) null else value.optString("override"),
                        value.optString("selected"), value.optString("now"), groups,
                        value.optBoolean("locked"), value.optJSONArray("candidates")?.let { strings(it) }
                    )
                )
            }
            return result
        }
    }
}
