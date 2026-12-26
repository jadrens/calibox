package dev.calibox.android.app

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.content.DialogInterface.OnShowListener
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import android.widget.AdapterView.OnItemClickListener
import dev.calibox.android.R
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.QueryListener
import dev.calibox.android.app.Ui.SearchBar
import java.text.Collator
import java.util.*
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.function.Consumer
import kotlin.Any
import kotlin.Comparator
import kotlin.Exception
import kotlin.Int
import kotlin.Long
import kotlin.RuntimeException

/** Picks the apps VPN mode's per-app routing applies to.  */
internal object AppPicker {
    /** `closed` runs once the picker is gone, or failed to open.  */
    fun show(
        activity: MainActivity, current: MutableSet<String?>, save: Consumer<MutableSet<String?>?>,
        closed: Runnable
    ) {
        activity.toast(activity.getString(R.string.apps_loading))
        activity.async<MutableList<Entry?>?>(
            Work { load(activity) },
            Done { entries: MutableList<Entry?>? -> AppPicker.open(activity, entries!!, current, save, closed) },
            Done { error: Exception ->
                closed.run()
                activity.toast(MainActivity.message(error))
            })
    }

    /** Installed apps that can use the network at all, except this one, which always stays in.  */
    private fun load(context: Context): MutableList<Entry?> {
        val manager = context.getPackageManager()
        val apps: MutableList<ApplicationInfo> = ArrayList<ApplicationInfo>()
        try {
            for (info in manager.getInstalledPackages(PackageManager.GET_PERMISSIONS)) if (info.applicationInfo != null && requests(
                    info,
                    Manifest.permission.INTERNET
                )
            ) apps.add(info.applicationInfo!!)
        } catch (tooLarge: RuntimeException) {
            // Every permission of every package can exceed the binder limit on crowded devices.
            apps.clear()
            for (app in manager.getInstalledApplications(0)) if (manager.checkPermission(
                    Manifest.permission.INTERNET,
                    app.packageName
                )
                == PackageManager.PERMISSION_GRANTED
            ) apps.add(app)
        }
        val entries: MutableList<Entry?> = ArrayList<Entry?>()
        for (app in apps) {
            if (app.packageName == context.getPackageName()) continue
            val system = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    && (app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            entries.add(Entry(app.packageName, app.loadLabel(manager).toString(), system, app))
        }
        val collator = Collator.getInstance()
        entries.sortWith(Comparator { a: Entry?, b: Entry? -> collator.compare(a!!.label, b!!.label) })
        return entries
    }

    private fun requests(info: PackageInfo, permission: String): Boolean {
        if (info.requestedPermissions == null) return false
        for (name in info.requestedPermissions) if (permission == name) return true
        return false
    }

    private fun open(
        a: MainActivity, all: MutableList<Entry?>, current: MutableSet<String?>,
        save: Consumer<MutableSet<String?>?>, closed: Runnable
    ) {
        val selected: MutableSet<String?> = TreeSet<String?>(current)
        // Chosen apps first, so the current choice is visible without scrolling.
        val ordered: MutableList<Entry> = ArrayList<Entry>(all)
        ordered.sortWith(Comparator { x: Entry?, y: Entry? ->
            java.lang.Boolean.compare(
                !selected.contains(x!!.name),
                !selected.contains(y!!.name)
            )
        })
        val shown: MutableList<Entry> = ArrayList<Entry>()
        val manager = a.getPackageManager()
        // Icons decode off the UI thread, one at a time, into a bounded cache.
        val icons = LruCache<String?, Drawable?>(120)
        val iconLoader =
            Executors.newSingleThreadExecutor()
        val main = Handler(Looper.getMainLooper())

        val root = Ui.vertical(a)
        val pad = Ui.dp(a, 16f)
        root.setPadding(pad, Ui.dp(a, 8f), pad, 0)
        val search = SearchBar(a, a.getString(R.string.apps_search))
        root.addView(search, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 4f))
        val system = Ui.switchRow(a, a.getString(R.string.apps_show_system))
        root.addView(system, Ui.matchWidth())
        val empty = Ui.text(a, a.getString(R.string.apps_none), 13f, R.color.app_on_surface_variant)
        empty.setGravity(Gravity.CENTER)
        empty.setPadding(0, pad, 0, pad)
        root.addView(empty, Ui.matchWidth())
        val list = ListView(a)
        list.setDivider(null)
        val height = (a.getResources().getDisplayMetrics().heightPixels * 0.55f).toInt()
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height))

        val adapter: BaseAdapter = object : BaseAdapter() {
            override fun getCount(): Int {
                return shown.size
            }

            override fun getItem(position: Int): Any {
                return shown.get(position)
            }

            override fun getItemId(position: Int): Long {
                return position.toLong()
            }

            override fun getView(position: Int, view: View?, parent: ViewGroup?): View {
                var view = view
                if (view == null) view = row(a)
                val entry = shown.get(position)
                val row = view as LinearLayout
                val image = row.getChildAt(0) as ImageView
                image.setTag(entry.name)
                val icon = icons.get(entry.name)
                image.setImageDrawable(icon)
                if (icon == null) {
                    try {
                        iconLoader.execute(Runnable {
                            if (entry.name != image.getTag()) return@Runnable  // Scrolled past.

                            val loaded = entry.info.loadIcon(manager)
                            main.post(Runnable {
                                icons.put(entry.name, loaded)
                                if (entry.name == image.getTag()) image.setImageDrawable(loaded)
                            })
                        })
                    } catch (ignored: RejectedExecutionException) {
                    }
                }
                val texts = row.getChildAt(1) as LinearLayout
                (texts.getChildAt(0) as TextView).setText(entry.label)
                (texts.getChildAt(1) as TextView).setText(entry.name)
                (row.getChildAt(2) as CheckBox).setChecked(selected.contains(entry.name))
                return view
            }
        }
        list.setAdapter(adapter)
        val filter = Runnable {
            val query = search.text().trim { it <= ' ' }.lowercase()
            shown.clear()
            for (entry in ordered) {
                if (entry.system && !system.isChecked() && !selected.contains(entry.name)) continue
                if (!query.isEmpty() && !entry.label.lowercase().contains(query) && !entry.name.lowercase()
                        .contains(query)
                ) continue
                shown.add(entry)
            }
            empty.setVisibility(if (shown.isEmpty()) View.VISIBLE else View.GONE)
            list.setVisibility(if (shown.isEmpty()) View.GONE else View.VISIBLE)
            adapter.notifyDataSetChanged()
        }
        list.setOnItemClickListener(OnItemClickListener { parent: AdapterView<*>?, view: View?, position: Int, id: Long ->
            val name = shown.get(position).name
            if (!selected.remove(name)) selected.add(name)
            adapter.notifyDataSetChanged()
        })
        search.listener(QueryListener { text: String -> filter.run() })
        system.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: kotlin.Boolean -> filter.run() })
        filter.run()

        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.apps_choose)
            .setView(root)
            .setPositiveButton(android.R.string.ok, DialogInterface.OnClickListener { d: DialogInterface?, w: Int ->
                // Keep choices for apps not installed right now; the VPN skips them.
                save.accept(Collections.unmodifiableSet<String?>(selected))
            })
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.apps_clear, null)
            .create()
        dialog.setOnShowListener(OnShowListener { d: DialogInterface? ->
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(View.OnClickListener { v: View? ->
                selected.clear()
                filter.run()
            })
        })
        a.track(dialog, Runnable {
            iconLoader.shutdownNow()
            closed.run()
        })
        dialog.show()
    }

    private fun row(context: Context): LinearLayout {
        val row = Ui.horizontal(context)
        row.setGravity(Gravity.CENTER_VERTICAL)
        row.setMinimumHeight(Ui.dp(context, 52f))
        row.setPadding(0, Ui.dp(context, 4f), 0, Ui.dp(context, 4f))
        val icon = ImageView(context)
        val size = Ui.dp(context, 36f)
        row.addView(icon, LinearLayout.LayoutParams(size, size))
        val texts = Ui.vertical(context)
        texts.setPadding(Ui.dp(context, 12f), 0, Ui.dp(context, 8f), 0)
        texts.addView(Ui.single(Ui.text(context, "", 14f, R.color.app_on_surface)))
        texts.addView(Ui.single(Ui.text(context, "", 11f, R.color.app_on_surface_variant)))
        row.addView(texts, Ui.weight(1f))
        val check = CheckBox(context)
        // The row takes the tap; the box only shows the state.
        check.setClickable(false)
        check.setFocusable(false)
        row.addView(check, Ui.wrap())
        return row
    }

    private class Entry(val name: String, val label: String, val system: kotlin.Boolean, val info: ApplicationInfo)
}
