package dev.calibox.android.app

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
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
import java.io.IOException
import java.time.OffsetDateTime

/** Dynamic rules, which can be edited here, then the running core's own rules and rule providers.  */
internal class RulesPage(activity: MainActivity) : Page(activity) {
    private class Rule(val index: Int, val type: String, val payload: String, val proxy: String, val size: Int)
    private class Provider(
        val name: String, val behavior: String, val vehicle: String, val count: Int, val updatedAt: String
    )

    private val rules = ArrayList<Rule>()
    private val providers = ArrayList<Provider>()
    private val dynamic = ArrayList<RouteRule>()
    private var slots: List<String> = emptyList()
    private var dynamicSupported = false
    private val visibleRows = ArrayList<Any>()
    private val adapter = Adapter()
    private var filter = QueryFilter.parse("")
    private var empty: TextView? = null
    private var loading = false
    private var version = 0

    override fun title(): String? = activity.getString(R.string.nav_rules)

    override fun icon(): Int = R.drawable.ic_tune

    override fun build(): View {
        val column = Ui.vertical(activity)
        val search = SearchBar(activity, activity.getString(R.string.rules_filter))
            .listener(QueryListener { text: String ->
                filter = QueryFilter.parse(text)
                apply()
            })
        column.addView(search, Ui.margins(Ui.matchWidth(), activity, 16f, 6f, 16f, 8f))
        empty = Ui.text(activity, activity.getString(R.string.loading), 14f, R.color.app_on_surface_variant)
        empty!!.setGravity(Gravity.CENTER)
        empty!!.setPadding(0, Ui.dp(activity, 48f), 0, 0)
        column.addView(empty, Ui.matchWidth())
        val list = ListView(activity)
        list.setDivider(null)
        list.setSelector(android.R.color.transparent)
        list.setClipToPadding(false)
        val pad = Ui.dp(activity, 16f)
        list.setPadding(pad, 0, pad, pad)
        activity.floatAbove(list)
        list.setAdapter(adapter)
        list.setOnItemClickListener { _, _, position, _ ->
            val row = visibleRows[position]
            if (row is Provider) confirmUpdate(row)
            if (row is RouteRule) RouteRuleDialog.show(activity, row, slots) { load() }
        }
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return column
    }

    override fun addActions(bar: LinearLayout) {
        if (dynamicSupported) {
            val add = Ui.button(activity, activity.getString(R.string.route_add), false)
            add.setMinHeight(Ui.dp(activity, 36f))
            add.setOnClickListener { RouteRuleDialog.show(activity, null, slots) { load() } }
            bar.addView(add)
        }
        val refresh = Ui.iconButton(activity, R.drawable.ic_refresh, activity.getString(R.string.refresh))
        refresh.setOnClickListener { load() }
        bar.addView(refresh)
    }

    override fun onShow() {
        load()
    }

    override fun onEndpointChanged() {
        version++
        loading = false
        rules.clear()
        providers.clear()
        dynamic.clear()
        if (activity.isActive(this)) load()
    }

    private class LoadedRules(
        val rules: ArrayList<Rule>,
        val providers: ArrayList<Provider>,
        val dynamic: ArrayList<RouteRule>,
        val slots: List<String>,
        val hasDynamic: Boolean
    )

    private fun load() {
        if (loading) return
        loading = true
        val current = ++version
        val api = activity.api()
        activity.async<LoadedRules>(Work {
            val rulesJson = api.json("/rules")
            val providersJson = providersOrEmpty(api)
            val dynamicJson = dynamicOrEmpty(api)
            parseSnapshot(rulesJson, providersJson, dynamicJson)
        }, Done { snap: LoadedRules ->
            if (current != version) return@Done
            loading = false
            rules.clear()
            rules.addAll(snap.rules)
            providers.clear()
            providers.addAll(snap.providers)
            dynamic.clear()
            dynamic.addAll(snap.dynamic)
            slots = snap.slots
            if (dynamicSupported != snap.hasDynamic) {
                dynamicSupported = snap.hasDynamic
                if (activity.isActive(this)) activity.refreshDashboardChrome()
            }
            apply()
        }, Done { e: Exception ->
            if (current != version) return@Done
            loading = false
            rules.clear()
            providers.clear()
            dynamic.clear()
            apply()
            empty?.setText(activity.getString(R.string.rules_read_failed, MainActivity.message(e)))
        })
    }

    private fun parseSnapshot(
        rulesJson: JSONObject,
        providersJson: JSONObject,
        dynamicJson: JSONObject
    ): LoadedRules {
        val list = rulesJson.optJSONArray("rules")
        val parsedRules = ArrayList<Rule>(list?.length() ?: 0)
        if (list != null) for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            parsedRules.add(
                Rule(
                    item.optInt("index", i), item.optString("type"), item.optString("payload"),
                    item.optString("proxy"), item.optInt("size", -1)
                )
            )
        }
        val parsedProviders = ArrayList<Provider>()
        val map = providersJson.optJSONObject("providers")
        if (map != null) {
            for (key in map.keys()) {
                val item = map.optJSONObject(key) ?: continue
                parsedProviders.add(
                    Provider(
                        item.optString("name", key), item.optString("behavior"), item.optString("vehicleType"),
                        item.optInt("ruleCount"), item.optString("updatedAt")
                    )
                )
            }
            parsedProviders.sortBy { it.name.lowercase() }
        }

        val dynList = dynamicJson.optJSONArray("rules")
        val slotList = dynamicJson.optJSONArray("slots")
        val parsedSlots = if (slotList == null) emptyList() else (0 until slotList.length()).map { slotList.optString(it) }
        val inactive = HashMap<Long, String>()
        val skipped = dynamicJson.optJSONArray("inactive")
        if (skipped != null) for (i in 0 until skipped.length()) {
            val item = skipped.optJSONObject(i) ?: continue
            inactive[item.optLong("id")] = item.optString("reason")
        }
        val parsedDynamic = ArrayList<RouteRule>(dynList?.length() ?: 0)
        if (dynList != null) for (i in 0 until dynList.length()) {
            val item = dynList.optJSONObject(i) ?: continue
            val id = item.optLong("id")
            parsedDynamic.add(
                RouteRule(
                    id, item.optString("rule"), item.optBoolean("enabled"), item.optInt("priority"),
                    item.optString("slot"), if (item.isNull("note")) "" else item.optString("note"), inactive[id]
                )
            )
        }
        return LoadedRules(parsedRules, parsedProviders, parsedDynamic, parsedSlots, dynList != null)
    }

    private fun apply() {
        visibleRows.clear()
        val noFilter = filter.isEmpty()
        val shownDynamic: List<RouteRule> = if (noFilter) {
            dynamic
        } else {
            dynamic.filter { r ->
                filter.matches(
                    { f ->
                        when (f) {
                            "rule", "payload" -> r.rule
                            "slot" -> r.slot
                            "note" -> r.note
                            else -> null
                        }
                    },
                    { t ->
                        r.rule.contains(t, ignoreCase = true) ||
                            r.slot.contains(t, ignoreCase = true) ||
                            r.note.contains(t, ignoreCase = true)
                    }
                )
            }
        }
        if (shownDynamic.isNotEmpty()) {
            visibleRows.add(activity.getString(R.string.route_count, shownDynamic.size))
            visibleRows.addAll(shownDynamic)
        }
        val shownProviders: List<Provider> = if (noFilter) {
            providers
        } else {
            providers.filter { p ->
                filter.matches(
                    { f ->
                        when (f) {
                            "provider", "name" -> p.name
                            "behavior" -> p.behavior
                            "type" -> p.vehicle
                            else -> null
                        }
                    },
                    { t ->
                        p.name.contains(t, ignoreCase = true) ||
                            p.behavior.contains(t, ignoreCase = true) ||
                            p.vehicle.contains(t, ignoreCase = true)
                    }
                )
            }
        }
        val shownRules: List<Rule> = if (noFilter) {
            rules
        } else {
            rules.filter { r ->
                filter.matches(
                    { f ->
                        when (f) {
                            "type" -> r.type
                            "payload" -> r.payload
                            "proxy", "node" -> r.proxy
                            else -> null
                        }
                    },
                    { t ->
                        r.type.contains(t, ignoreCase = true) ||
                            r.payload.contains(t, ignoreCase = true) ||
                            r.proxy.contains(t, ignoreCase = true)
                    }
                )
            }
        }
        if (shownProviders.isNotEmpty()) {
            visibleRows.add(activity.getString(R.string.rules_providers, shownProviders.size))
            visibleRows.addAll(shownProviders)
        }
        if (shownRules.isNotEmpty()) {
            visibleRows.add(activity.getString(R.string.rules_count, shownRules.size, rules.size))
            visibleRows.addAll(shownRules)
        }
        empty?.let {
            it.setVisibility(if (visibleRows.isEmpty()) View.VISIBLE else View.GONE)
            it.setText(
                when {
                    loading -> R.string.loading
                    rules.isEmpty() && providers.isEmpty() && dynamic.isEmpty() -> R.string.rules_none
                    else -> R.string.rules_no_match
                }
            )
        }
        adapter.notifyDataSetChanged()
    }

    private fun confirmUpdate(provider: Provider) {
        if (provider.vehicle != "HTTP") return
        val dialog = AlertDialog.Builder(activity)
            .setTitle(provider.name)
            .setMessage(R.string.rules_provider_update_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.rules_provider_update) { _, _ -> update(provider) }
            .create()
        activity.track(dialog, null)
        dialog.show()
    }

    private fun update(provider: Provider) {
        val api = activity.api()
        val path = "/providers/rules/" + Controller.encode(provider.name)
        activity.async<Boolean>(Work {
            val result = api.call("PUT", path, null, 30000)
            if (!result.ok()) throw IOException(result.error())
            true
        }, Done { _: Boolean ->
            activity.toast(activity.getString(R.string.proxies_provider_updated, provider.name))
            load()
        }, Done { e: Exception ->
            activity.toast(activity.getString(R.string.proxies_provider_error, provider.name, MainActivity.message(e)))
        })
    }

    private fun since(iso: String): String {
        if (iso.isEmpty()) return ""
        return try {
            val then = OffsetDateTime.parse(iso).toInstant().toEpochMilli()
            val diff = System.currentTimeMillis() - then
            if (diff < 0 || then < 86400000L) "" else Ui.elapsed(activity, diff)
        } catch (e: Exception) {
            ""
        }
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = visibleRows.size
        override fun getItem(position: Int): Any = visibleRows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getViewTypeCount(): Int = 2
        override fun getItemViewType(position: Int): Int = if (visibleRows[position] is String) 0 else 1
        override fun isEnabled(position: Int): Boolean = visibleRows[position].let { it is Provider || it is RouteRule }

        override fun getView(position: Int, convert: View?, parent: ViewGroup?): View {
            val row = visibleRows[position]
            val view = convert as? TextView ?: Ui.text(activity, "", 13f, R.color.app_on_surface).also {
                it.setLayoutParams(
                    AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                )
            }
            val muted = Ui.color(activity, R.color.app_on_surface_variant)
            val text = SpannableStringBuilder()
            when (row) {
                is String -> {
                    view.setPadding(Ui.dp(activity, 4f), Ui.dp(activity, 14f), Ui.dp(activity, 4f), Ui.dp(activity, 6f))
                    view.setTextColor(Ui.color(activity, R.color.app_primary))
                    view.setTypeface(Typeface.DEFAULT_BOLD)
                    view.setText(row)
                    return view
                }

                is Provider -> {
                    text.append(row.name)
                    text.setSpan(StyleSpan(Typeface.BOLD), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val start = text.length
                    val updated = since(row.updatedAt)
                    text.append("\n").append(
                        activity.resources.getQuantityString(R.plurals.rules_provider_count, row.count, row.count)
                    ).append(" · ").append(row.behavior).append(" · ").append(row.vehicle)
                    if (updated.isNotEmpty()) text.append(" · ").append(activity.getString(R.string.rules_updated, updated))
                    text.setSpan(ForegroundColorSpan(muted), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }

                is RouteRule -> {
                    text.append(row.rule)
                    text.setSpan(StyleSpan(Typeface.BOLD), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (!row.enabled) text.setSpan(ForegroundColorSpan(muted), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val start = text.length
                    text.append("\n").append(row.slot).append(" · P").append(row.priority.toString())
                    if (!row.enabled) text.append(" · ").append(activity.getString(R.string.route_off))
                    if (row.note.isNotEmpty()) text.append(" · ").append(row.note)
                    text.setSpan(ForegroundColorSpan(muted), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (row.inactive != null) {
                        val at = text.length
                        text.append(" · ").append(activity.getString(R.string.route_inactive))
                        text.setSpan(
                            ForegroundColorSpan(Ui.color(activity, R.color.app_warn)), at, text.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }

                is Rule -> {
                    text.append((row.index + 1).toString()).append("  ")
                    text.setSpan(ForegroundColorSpan(muted), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val start = text.length
                    text.append(row.type)
                    text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (row.payload.isNotEmpty()) text.append("  ").append(row.payload)
                    if (row.size >= 0) text.append(" (").append(row.size.toString()).append(")")
                    val arrow = text.length
                    text.append("  →  ").append(row.proxy)
                    text.setSpan(
                        ForegroundColorSpan(Ui.color(activity, R.color.app_primary)), arrow, text.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            }
            view.setTypeface(Typeface.DEFAULT)
            view.setTextColor(Ui.color(activity, R.color.app_on_surface))
            view.setPadding(Ui.dp(activity, 4f), Ui.dp(activity, 7f), Ui.dp(activity, 4f), Ui.dp(activity, 7f))
            view.setBackgroundColor(if (position % 2 == 0) 0 else Ui.color(activity, R.color.app_surface))
            view.setText(text)
            return view
        }
    }

    companion object {
        // Older cores have no dynamic rules; the page then shows only the profile's.
        private fun dynamicOrEmpty(api: Controller): JSONObject {
            return try {
                api.json("/route/rules")
            } catch (e: Exception) {
                JSONObject()
            }
        }

        // Cores without rule providers answer 404; that is not an error for this page.
        private fun providersOrEmpty(api: Controller): JSONObject {
            return try {
                api.json("/providers/rules")
            } catch (e: Exception) {
                JSONObject()
            }
        }
    }
}
