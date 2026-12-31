package dev.calibox.android.app

import android.animation.LayoutTransition
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.DialogInterface.OnShowListener
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.View.OnLongClickListener
import android.widget.*
import dev.calibox.android.AtomicFiles
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import dev.calibox.android.VpnCoreService
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.ProfileDownload.Counting
import dev.calibox.android.app.ProfileDownload.HttpStatusException
import dev.calibox.android.app.ProfileDownload.Progress
import dev.calibox.android.app.Ui.SegmentListener
import dev.calibox.android.app.Ui.Segmented
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import kotlin.Boolean
import kotlin.Exception
import kotlin.IllegalArgumentException
import kotlin.Int
import kotlin.Long
import kotlin.RuntimeException
import kotlin.Suppress
import kotlin.Throws
import kotlin.arrayOf
import kotlin.math.min
import kotlin.plus

/**
 * Several saved profiles, each with its own source and download settings. Tapping one makes
 * it the profile in use: it is checked, installed as the shared clash_profile.yaml and the
 * running core reloads. Below, the compatibility option that applies to all of them.
 */
internal class ProfilePage(activity: MainActivity) : Page(activity) {
    private var busy = false
    private var kernelReady = true
    private var adoptedLegacy = false
    private var profiles = Profiles()

    private var list: LinearLayout? = null
    private var empty: TextView? = null
    private var importButton: TextView? = null
    private var addButton: TextView? = null
    private var nodesButton: TextView? = null
    private var progressPanel: LinearLayout? = null
    private var progressStage: TextView? = null
    private var progressBytes: TextView? = null
    private var progressBar: ProgressBar? = null
    private var profileLog: TextView? = null

    private var profileDefaults: Switch? = null
    private var bindingOptions = false
    private var autoUpdating = false

    override fun title(): String? {
        return activity.getString(R.string.settings_profile)
    }

    override fun icon(): Int {
        return R.drawable.ic_cloud_download
    }

    override fun build(): View {
        val column = Ui.vertical(activity)
        column.addView(buildProfiles(), Ui.cardParams(activity))
        column.addView(buildProfileOptions(), Ui.cardParams(activity))
        return scroll(column)
    }

    override fun onShow() {
        activity.async<Deployer.Status>(
            Work { Deployer.currentStatus(activity) },
            Done { status: Deployer.Status -> this.bindStatus(status) })
        reload()
        bindOptions()
        autoUpdate()
    }

    /** Reads the list (adopting an existing profile the first time) and redraws it.  */
    private fun reload() {
        activity.async<Profiles>(Work { ProfileStore.load(activity) }, Done { loaded: Profiles ->
            profiles = loaded
            bindList()
            adoptLegacyUrl()
        }, Done { e: Exception -> profileLog(activity.getString(R.string.failed, MainActivity.message(e))) })
    }

    /** Takes the URL of a hand-written update.sh once, for a root profile that has none.  */
    private fun adoptLegacyUrl() {
        val active = profiles.active()
        if (adoptedLegacy || active == null || active.remote() || VpnCore.vpnMode(activity)) return
        adoptedLegacy = true
        val id = active.id
        activity.async<String?>(Work { Deployer.legacySubscription() }, Done { url: String? ->
            val entry = profiles.get(id)
            if (url!!.isEmpty() || entry == null || entry.remote()) return@Done
            entry.url = url
            save()
            bindList()
        })
    }

    /** VPN mode checks profiles with the bundled kernel, so it has to be in the APK.  */
    private fun bindStatus(status: Deployer.Status) {
        kernelReady = !status.vpn || status.kernelBundled
        bindButtons()
    }

    private fun setBusy(value: Boolean) {
        busy = value
        bindButtons()
        bindList()
    }

    private fun bindButtons() {
        Ui.setEnabled(checkNotNull(importButton), !busy && kernelReady)
        Ui.setEnabled(checkNotNull(addButton), !busy && kernelReady)
        Ui.setEnabled(checkNotNull(nodesButton), !busy && kernelReady)
    }

    private fun profileLog(line: String?) {
        Ui.appendLog(activity, checkNotNull(profileLog), line)
    }

    private fun save(): Boolean {
        try {
            ProfileStore.save(activity, profiles)
            ProfileAutoUpdateService.sync(activity, profiles.hasAutoUpdate())
            return true
        } catch (e: IOException) {
            activity.toast(MainActivity.message(e))
            return false
        }
    }

    // ----- List -----------------------------------------------------------------------------
    private fun buildProfiles(): View {
        val a = activity
        val card = Ui.card(a)
        val transition = LayoutTransition()
        transition.enableTransitionType(LayoutTransition.CHANGING)
        card.setLayoutTransition(transition)
        card.addView(Ui.cardTitle(a, R.drawable.ic_cloud_download, a.getString(R.string.profiles_title)))
        list = Ui.vertical(a)
        card.addView(list, Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 0f))
        empty = Ui.text(a, a.getString(R.string.profiles_empty), 13f, R.color.app_on_surface_variant)
        empty!!.setPadding(0, Ui.dp(a, 6f), 0, Ui.dp(a, 6f))
        card.addView(empty)
        card.addView(buildProgress(), Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        importButton = Ui.button(a, a.getString(R.string.profiles_import), false)
        importButton!!.setOnClickListener(View.OnClickListener { v: View? -> pickProfile() })
        addButton = Ui.button(a, a.getString(R.string.profiles_add_url), true)
        addButton!!.setOnClickListener(View.OnClickListener { v: View? -> edit(null, null) })
        card.addView(Ui.buttonRow(a, importButton, addButton), Ui.margins(Ui.matchWidth(), a, 0f, 12f, 0f, 0f))
        nodesButton = Ui.button(a, a.getString(R.string.profiles_nodes), false)
        nodesButton!!.setOnClickListener { pasteNodes("") }
        card.addView(nodesButton, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        profileLog = Ui.logView(a)
        card.addView(profileLog, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        bindList()
        return card
    }

    private fun bindList() {
        if (list == null) return
        list!!.removeAllViews()
        for (entry in profiles.list) {
            val params = Ui.matchWidth()
            if (list!!.getChildCount() > 0) params.topMargin = Ui.dp(activity, 8f)
            list!!.addView(row(entry), params)
        }
        empty!!.setVisibility(if (profiles.list.isEmpty()) View.VISIBLE else View.GONE)
    }

    /**
     * Source icon, name and a line with where it comes from and when it last changed. The one
     * in use is tinted and ticked; the buttons update (subscriptions only) and edit.
     */
    private fun row(entry: Profiles.Entry): View {
        val a = activity
        val inUse = entry.id == profiles.active
        val row = Ui.horizontal(a)
        row.setMinimumHeight(Ui.dp(a, 64f))
        row.setPadding(Ui.dp(a, 14f), Ui.dp(a, 8f), Ui.dp(a, 4f), Ui.dp(a, 8f))
        row.setBackground(
            Ui.rounded(
                Ui.color(
                    a, if (inUse)
                        R.color.app_secondary_container
                    else
                        R.color.app_surface_variant
                ), Ui.dp(a, Ui.LIST_RADIUS).toFloat()
            )
        )
        Ui.clickable(row, Ui.LIST_RADIUS)
        Ui.press(row)
        val fg = if (inUse) R.color.app_on_secondary_container else R.color.app_on_surface
        val source = Ui.icon(
            a, if (entry.remote()) R.drawable.ic_cloud_download else R.drawable.ic_file,
            if (inUse) R.color.app_on_secondary_container else R.color.app_on_surface_variant, 22f
        )
        source.setContentDescription(a.getString(if (entry.remote()) R.string.profiles_title else R.string.profiles_local))
        row.addView(source, Ui.margins(LinearLayout.LayoutParams(Ui.dp(a, 22f), Ui.dp(a, 22f)), a, 0f, 0f, 14f, 0f))

        val texts = Ui.vertical(a)
        val nameRow = Ui.horizontal(a)
        val name = Ui.single(Ui.text(a, entry.name, 15f, fg))
        name.setTypeface(Typeface.DEFAULT_BOLD)
        nameRow.addView(
            name, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        )
        if (inUse) {
            val tick = Ui.icon(a, R.drawable.ic_check_circle, R.color.app_primary, 16f)
            tick.setContentDescription(a.getString(R.string.profiles_in_use))
            nameRow.addView(
                tick,
                Ui.margins(LinearLayout.LayoutParams(Ui.dp(a, 16f), Ui.dp(a, 16f)), a, 6f, 0f, 0f, 0f)
            )
        }
        texts.addView(nameRow, Ui.matchWidth())
        val where =
            if (entry.remote()) Profiles.nameForUrl(entry.url) else a.getString(R.string.profiles_local)
        val `when`: String? = if (entry.updated > 0)
            a.getString(
                R.string.profiles_updated_ago,
                Ui.elapsed(a, System.currentTimeMillis() - entry.updated)
            )
        else
            a.getString(R.string.profiles_never_updated)
        // A name taken from the host would only repeat it.
        var line = if (where.equals(entry.name, ignoreCase = true)) `when` else where + " · " + `when`
        if (entry.remote() && entry.interval > 0) line += " · " + a.getString(R.string.profiles_auto, intervalLabel(entry.interval))
        val detail = Ui.single(
            Ui.text(
                a, line, 12f,
                if (inUse) R.color.app_on_secondary_container else R.color.app_on_surface_variant
            )
        )
        detail.setPadding(0, Ui.dp(a, 2f), 0, 0)
        texts.addView(detail)
        row.addView(texts, Ui.weight(1f))

        if (entry.remote()) {
            val update = Ui.iconButton(
                a, R.drawable.ic_refresh,
                a.getString(R.string.profiles_update, entry.name)
            )
            update.setImageTintList(ColorStateList.valueOf(Ui.color(a, fg)))
            update.setOnClickListener(View.OnClickListener { v: View? -> update(entry) })
            Ui.setEnabled(update, !busy && kernelReady)
            row.addView(update)
        }
        val editButton = Ui.iconButton(a, R.drawable.ic_edit, a.getString(R.string.profiles_edit))
        editButton.setImageTintList(ColorStateList.valueOf(Ui.color(a, fg)))
        editButton.setOnClickListener(View.OnClickListener { v: View? -> edit(entry, null) })
        row.addView(editButton)

        row.setContentDescription(entry.name + ", " + where + (if (inUse) ", " + a.getString(R.string.profiles_in_use) else ""))
        row.setOnClickListener(View.OnClickListener { v: View? ->
            if (!inUse || !VpnCore.profile(activity).isFile()) activate(entry)
        })
        row.setOnLongClickListener(OnLongClickListener { v: View? ->
            edit(entry, null)
            true
        })
        Ui.setEnabled(row, !busy)
        return row
    }

    // ----- Actions --------------------------------------------------------------------------
    private fun activate(entry: Profiles.Entry) {
        if (busy || !kernelReady) return
        val store = ProfileStore.file(activity, entry.id)
        val id = entry.id
        runInstall(
            activity.getString(R.string.profiles_switching, entry.name),
            R.string.profile_stage_reading, Installer { vpn: Boolean, progress: Progress? ->
                VpnCore.useStoredProfile(activity, store, ProfileStore.overrideFile(activity, id), vpn)
                ""
            }, true, Runnable {
            profiles.active = id
            save()
            activity.toast(activity.getString(R.string.profiles_switched, entry.name))
        }, null)
    }

    private fun intervalLabel(hours: Int): String {
        return when {
            hours <= 0 -> activity.getString(R.string.profiles_interval_off)
            hours % 24 == 0 -> activity.getString(R.string.profiles_interval_days, hours / 24)
            else -> activity.getString(R.string.profiles_interval_hours, hours)
        }
    }

    /**
     * Updates every subscription whose interval has passed, one after another. Runs when the
     * app opens and when this page is shown; a failed one keeps its old file and is retried next time.
     */
    fun autoUpdate() {
        if (busy || autoUpdating || ProfileAutoUpdateService.isRunning()) return
        autoUpdating = true
        activity.async<Profiles>(Work { ProfileStore.load(activity) }, Done { loaded: Profiles ->
            profiles = loaded
            bindList()
            val ids = profiles.due(System.currentTimeMillis()).map { it.id }.toMutableList()
            updateNext(ids)
        }, Done { _: Exception -> autoUpdating = false })
    }

    private fun updateNext(ids: MutableList<String>) {
        val entry = if (ids.isEmpty()) null else profiles.get(ids.removeAt(0))
        if (entry == null || busy || !kernelReady) {
            autoUpdating = false
            return
        }
        view()
        download(entry, entry.id == profiles.active, Runnable {
            entry.updated = System.currentTimeMillis()
            save()
            bindList()
            activity.main.post { updateNext(ids) }
        }, Runnable { activity.main.post { updateNext(ids) } })
    }

    private fun update(entry: Profiles.Entry) {
        if (busy || !kernelReady) return
        val inUse = entry.id == profiles.active
        download(entry, inUse, Runnable {
            entry.updated = System.currentTimeMillis()
            save()
            activity.toast(activity.getString(R.string.deploy_profile_updated))
        }, null)
    }

    /** Downloads an entry's subscription into its own file, with its own headers and proxy.  */
    private fun download(entry: Profiles.Entry, activate: Boolean, done: Runnable, failed: Runnable?) {
        val headers: MutableMap<String?, String?>
        var custom: Proxy? = null
        try {
            headers = ProfileDownload.parseHeaders(entry.headers)
            if (ProfileDownload.PROXY_CUSTOM == entry.proxyMode) custom = ProfileDownload.parseProxy(entry.proxy)
        } catch (e: IllegalArgumentException) {
            activity.toast(MainActivity.message(e))
            return
        }
        val customProxy = custom
        val url = entry.url
        val mode = entry.proxyMode
        val api = activity.api()
        val store = ProfileStore.file(activity, entry.id)
        val override = ProfileStore.overrideFile(activity, entry.id).takeIf { it.isFile() }
        runInstall(
            activity.getString(R.string.profiles_update, entry.name),
            R.string.profile_stage_connecting, checked(store, override, activate, ProfileSource { progress: Progress? ->
                var proxy = customProxy
                if (ProfileDownload.PROXY_CORE == mode) proxy = coreProxy(api)
                if (proxy != null && proxy !== Proxy.NO_PROXY) profileLog(
                    activity.getString(
                        R.string.profile_via_proxy,
                        proxy.address().toString()
                    )
                )
                if (!headers.isEmpty()) profileLog(
                    activity.getString(
                        R.string.profile_with_headers,
                        headers.keys.joinToString(", ")
                    )
                )
                try {
                    return@ProfileSource ProfileDownload.open(url, headers, proxy, progress)
                } catch (e: HttpStatusException) {
                    throw IOException(activity.getString(R.string.err_download, e.code), e)
                }
            }), activate, done, failed
        )
    }

    override fun addActions(bar: LinearLayout) {
        val scan = Ui.iconButton(activity, R.drawable.ic_qr_scan, activity.getString(R.string.profiles_scan))
        scan.setOnClickListener { scanQr() }
        bar.addView(scan)
    }

    /** The ways to add a profile, offered from the home screen and on first launch.  */
    fun chooseSource(title: String?, message: String?) {
        val a = activity
        val items = arrayOf(
            a.getString(R.string.profiles_scan), a.getString(R.string.profiles_add_url), a.getString(R.string.profiles_import)
        )
        val builder = AlertDialog.Builder(a).setTitle(title ?: a.getString(R.string.status_import_profile))
        if (message != null) {
            // A message and a list can't share one dialog, so the choices become buttons.
            builder.setMessage(message)
                .setPositiveButton(items[1]) { _, _ -> edit(null, null) }
                .setNeutralButton(items[0]) { _, _ -> scanQr() }
                .setNegativeButton(items[2]) { _, _ -> pickProfile() }
        } else {
            builder.setItems(items) { _, which ->
                when (which) {
                    0 -> scanQr()
                    1 -> edit(null, null)
                    else -> pickProfile()
                }
            }.setNegativeButton(R.string.cancel, null)
        }
        val dialog = builder.create()
        a.track(dialog, null)
        dialog.show()
    }

    fun scanQr() {
        if (busy) return
        com.google.zxing.integration.android.IntentIntegrator(activity)
            .setDesiredBarcodeFormats(com.google.zxing.integration.android.IntentIntegrator.QR_CODE)
            .setPrompt(activity.getString(R.string.profiles_scan_prompt))
            .setBeepEnabled(false)
            .setOrientationLocked(false)
            .initiateScan()
    }

    /** A scanned subscription opens the add dialog filled in, so it is checked before saving.  */
    fun scanned(text: String) {
        if (Profiles.isShareLinks(text)) {
            pasteNodes(text)
            return
        }
        val url = Profiles.urlFromScan(text)
        if (url == null) {
            activity.toast(activity.getString(R.string.profiles_scan_unsupported))
            return
        }
        val draft = Profiles.Entry()
        draft.id = ""
        draft.name = ""
        draft.url = url
        edit(null, draft)
    }

    /**
     * Adds nodes from share links to the profile in use, or makes them the first profile. The
     * kernel writes the profile anew, so the dialog says each time that its comments are lost.
     */
    private fun pasteNodes(links: String) {
        if (busy || !kernelReady) return
        val a = activity
        val target = profiles.active()
        val form = Ui.vertical(a)
        val pad = Ui.dp(a, 22f)
        form.setPadding(pad, Ui.dp(a, 8f), pad, 0)
        form.addView(Ui.label(a, a.getString(R.string.profiles_nodes_label)))
        val text = Ui.input(a, "vless://…", false)
        text.setSingleLine(false)
        text.setInputType(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        )
        text.setMinLines(4)
        text.setMaxLines(10)
        text.setGravity(Gravity.TOP or Gravity.START)
        text.setTypeface(Typeface.MONOSPACE)
        text.setText(links)
        form.addView(text, Ui.matchWidth())
        if (target != null) {
            var warning = a.getString(R.string.profiles_nodes_comments)
            if (target.remote()) warning += "\n" + a.getString(R.string.profiles_nodes_subscription)
            val hint = Ui.text(a, warning, 13f, R.color.app_warn)
            hint.setPadding(0, Ui.dp(a, 8f), 0, Ui.dp(a, 8f))
            form.addView(hint)
        }
        val scroll = ScrollView(a)
        scroll.addView(form)
        val dialog = AlertDialog.Builder(a)
            .setTitle(if (target == null) a.getString(R.string.profiles_nodes) else a.getString(R.string.profiles_nodes_title, target.name))
            .setView(scroll)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.profiles_nodes_add, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = text.getText().toString()
                if (Profiles.isShareLinks(value)) {
                    dialog.dismiss()
                    if (target == null) importNodes(value) else addNodes(target, value)
                } else {
                    a.toast(a.getString(R.string.profiles_nodes_needed))
                }
            }
        }
        a.track(dialog, null)
        dialog.show()
    }

    private fun addNodes(entry: Profiles.Entry, links: String) {
        val store = ProfileStore.file(activity, entry.id)
        val override = ProfileStore.overrideFile(activity, entry.id).takeIf { it.isFile() }
        var added: VpnCore.AddedNodes? = null
        runInstall(
            activity.getString(R.string.profiles_nodes_title, entry.name), R.string.profile_stage_checking,
            Installer { vpn: Boolean, progress: Progress? ->
                val result = VpnCore.addNodes(activity, store, links)
                added = result
                result.warnings.forEach { profileLog(it) }
                checked(store, override, true, ProfileSource { result.yaml.inputStream() }).run(vpn, progress)
            }, true, Runnable {
                val result = added ?: return@Runnable
                entry.updated = System.currentTimeMillis()
                save()
                activity.toast(
                    if (result.group.isEmpty()) activity.getString(R.string.profiles_nodes_added, result.count)
                    else activity.getString(R.string.profiles_nodes_added_group, result.count, result.group)
                )
            }, Runnable { pasteNodes(links) }
        )
    }

    private fun importNodes(links: String) {
        val entry = Profiles.Entry()
        entry.id = profiles.newId()
        entry.name = profiles.uniqueName(activity.getString(R.string.profiles_default_name))
        runInstall(
            activity.getString(R.string.profiles_nodes), R.string.profile_stage_checking,
            checked(ProfileStore.file(activity, entry.id), null, true, ProfileSource { links.byteInputStream() }),
            true, Runnable {
                entry.updated = System.currentTimeMillis()
                profiles.list.add(entry)
                profiles.active = entry.id
                save()
            }, Runnable { pasteNodes(links) }
        )
    }

    @Suppress("deprecation")
    private fun pickProfile() {
        val intent: Intent? = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        try {
            activity.startActivityForResult(intent, MainActivity.REQUEST_PROFILE)
        } catch (e: ActivityNotFoundException) {
            activity.toast(activity.getString(R.string.deploy_no_picker))
        }
    }

    /** A picked file becomes a new local profile; the first one is put in use straight away.  */
    fun importProfile(uri: Uri) {
        if (busy) return
        val fileName = displayName(uri)
        val entry = Profiles.Entry()
        entry.id = profiles.newId()
        val base: String = Profiles.nameForFile(fileName)
        entry.name =
            profiles.uniqueName(if (base.isEmpty()) activity.getString(R.string.profiles_default_name) else base)
        val first = profiles.active() == null
        runInstall(
            activity.getString(R.string.deploy_importing, fileName),
            R.string.profile_stage_reading,
            checked(ProfileStore.file(activity, entry.id), null, first, ProfileSource { progress: Progress? ->
                val input = activity.contentResolver.openInputStream(uri)
                    ?: throw IOException(activity.getString(R.string.deploy_read_failed))
                Counting(input, fileSize(uri), progress)
            }),
            first,
            Runnable {
            entry.updated = System.currentTimeMillis()
            profiles.list.add(entry)
            if (first) profiles.active = entry.id
            save()
            if (!first) activity.toast(activity.getString(R.string.profiles_added, entry.name))
        }, null)
    }

    private fun displayName(uri: Uri): String? {
        try {
            activity.getContentResolver().query(
                uri,
                arrayOf<String>(OpenableColumns.DISPLAY_NAME), null, null, null
            ).use { cursor ->
                if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0)
            }
        } catch (ignored: RuntimeException) {
        }
        return uri.getLastPathSegment()
    }

    private fun fileSize(uri: Uri?): Long {
        try {
            activity.getContentResolver().query(
                uri!!,
                arrayOf<String>(OpenableColumns.SIZE), null, null, null
            ).use { cursor ->
                if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0)
            }
        } catch (ignored: RuntimeException) {
        }
        return -1
    }

    // ----- Editor ---------------------------------------------------------------------------
    /**
     * Name, URL and download options of one profile; `entry` null adds a new one from a
     * URL. `draft` refills the fields after a failed first download.
     */
    private fun edit(entry: Profiles.Entry?, draft: Profiles.Entry?) {
        if (busy) return
        val a = activity
        val values = if (draft != null) draft else entry
        val form = Ui.vertical(a)
        val pad = Ui.dp(a, 22f)
        form.setPadding(pad, Ui.dp(a, 8f), pad, 0)

        form.addView(Ui.label(a, a.getString(R.string.profiles_name)))
        val name = Ui.input(a, a.getString(R.string.profiles_default_name), false)
        name.setInputType(InputType.TYPE_CLASS_TEXT)
        if (values != null) name.setText(values.name)
        form.addView(name, Ui.matchWidth())

        form.addView(Ui.label(a, a.getString(R.string.profiles_url)))
        val url = Ui.input(a, "https://…", false)
        if (values != null) url.setText(values.url)
        form.addView(url, Ui.matchWidth())
        val cleartextHint = Ui.text(a, a.getString(R.string.profiles_cleartext_warning), 12f, R.color.app_warn)
        cleartextHint.setPadding(0, Ui.dp(a, 4f), 0, 0)
        val bindCleartext = Runnable {
            cleartextHint.visibility = if (url.text.toString().trim().startsWith("http://", ignoreCase = true)) View.VISIBLE else View.GONE
        }
        url.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { bindCleartext.run() }
        })
        bindCleartext.run()
        form.addView(cleartextHint)

        form.addView(Ui.label(a, a.getString(R.string.profile_headers_label)))
        val headers = Ui.input(a, "Authorization: Bearer …\nUser-Agent: clash-verge/v2", false)
        headers.setSingleLine(false)
        headers.setMinLines(2)
        headers.setMaxLines(6)
        headers.setGravity(Gravity.TOP or Gravity.START)
        headers.setInputType(
            (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        )
        headers.setTypeface(Typeface.MONOSPACE)
        if (values != null) headers.setText(values.headers)
        form.addView(headers, Ui.matchWidth())
        val headersHint = Ui.text(
            a, a.getString(R.string.profile_headers_hint), 12f,
            R.color.app_on_surface_variant
        )
        headersHint.setPadding(0, Ui.dp(a, 4f), 0, 0)
        form.addView(headersHint)

        form.addView(Ui.label(a, a.getString(R.string.profile_proxy_label)))
        val proxyMode = Segmented(a).options(
            arrayOf<String>(
                ProfileDownload.PROXY_DIRECT,
                ProfileDownload.PROXY_CORE, ProfileDownload.PROXY_CUSTOM
            ), arrayOf<String?>(
                a.getString(R.string.profile_proxy_direct), a.getString(R.string.profile_proxy_core),
                a.getString(R.string.profile_proxy_custom)
            )
        )
        proxyMode.select(if (values != null) values.proxyMode else ProfileDownload.PROXY_DIRECT)
        form.addView(proxyMode, Ui.matchWidth())
        val proxy = Ui.input(a, "http://127.0.0.1:7890 · socks5://host:1080", false)
        if (values != null) proxy.setText(values.proxy)
        form.addView(proxy, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        val proxyHint = Ui.text(a, "", 12f, R.color.app_on_surface_variant)
        proxyHint.setPadding(0, Ui.dp(a, 4f), 0, Ui.dp(a, 8f))
        form.addView(proxyHint)
        val bindProxy = Runnable {
            val mode = proxyMode.selected()
            val custom = ProfileDownload.PROXY_CUSTOM == mode
            proxy.setVisibility(if (custom) View.VISIBLE else View.GONE)
            proxyHint.setText(
                if (ProfileDownload.PROXY_CORE == mode)
                    R.string.profile_proxy_core_hint
                else
                    if (custom) R.string.profile_proxy_custom_hint else R.string.profile_proxy_direct_hint
            )
        }
        proxyMode.listener(SegmentListener { value: String? -> bindProxy.run() })
        bindProxy.run()

        val autoSwitch = Ui.switchRow(a, a.getString(R.string.profiles_interval_label))
        val initialHours = values?.interval ?: 0
        autoSwitch.isChecked = initialHours > 0
        form.addView(autoSwitch, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))
        val interval = Segmented(a).options(
            INTERVALS.map { it.toString() }.toTypedArray(),
            INTERVALS.map { intervalLabel(it) }.toTypedArray()
        )
        interval.select((if (initialHours in INTERVALS) initialHours else DEFAULT_INTERVAL).toString())
        form.addView(interval, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        val intervalHint = Ui.text(a, a.getString(R.string.profiles_interval_hint), 12f, R.color.app_on_surface_variant)
        intervalHint.setPadding(0, Ui.dp(a, 4f), 0, Ui.dp(a, 8f))
        form.addView(intervalHint)
        val bindAuto = Runnable {
            val on = autoSwitch.isChecked
            interval.visibility = if (on) View.VISIBLE else View.GONE
            intervalHint.visibility = if (on) View.VISIBLE else View.GONE
        }
        autoSwitch.setOnCheckedChangeListener { _, _ -> bindAuto.run() }
        bindAuto.run()
        var editor: AlertDialog? = null
        if (entry != null) {
            val override = Ui.button(a, a.getString(R.string.profiles_override), false)
            override.setOnClickListener {
                editor?.dismiss()
                editOverride(entry)
            }
            form.addView(override, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 8f))
        }

        val scroll = ScrollView(a)
        scroll.addView(form)
        val adding = entry == null
        val builder = AlertDialog.Builder(a)
            .setTitle(if (adding) R.string.profiles_new else R.string.profiles_edit)
            .setView(scroll)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (adding) R.string.profiles_add_download else R.string.profiles_save, null)
        if (!adding) builder.setNeutralButton(R.string.profiles_delete, null)
        val dialog = builder.create()
        editor = dialog
        dialog.setOnShowListener(OnShowListener { d: DialogInterface? ->
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(View.OnClickListener { v: View? ->
                val result = Profiles.Entry()
                result.name = name.getText().toString().trim { it <= ' ' }
                result.url = url.getText().toString().trim { it <= ' ' }
                result.headers = headers.getText().toString().trim { it <= ' ' }
                result.proxyMode = proxyMode.selected()
                result.proxy = proxy.getText().toString().trim { it <= ' ' }
                result.interval = if (autoSwitch.isChecked) (interval.selected()?.toIntOrNull() ?: DEFAULT_INTERVAL) else 0
                val problem = check(result, adding)
                if (problem != null) {
                    activity.toast(problem)
                    return@OnClickListener
                }
                dialog.dismiss()
                if (adding) add(result)
                else apply(entry, result)
            })
            if (!adding) dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                .setOnClickListener(View.OnClickListener { v: View? ->
                    dialog.dismiss()
                    delete(entry)
                })
        })
        activity.track(dialog, null)
        dialog.show()
    }

    /** YAML laid over one profile when it runs; empty removes it. Checked with the kernel before it is kept.  */
    private fun editOverride(entry: Profiles.Entry) {
        if (busy) return
        val a = activity
        val file = ProfileStore.overrideFile(a, entry.id)
        a.async<String>(Work { if (file.isFile()) file.readText() else "" }, Done { current: String ->
            val form = Ui.vertical(a)
            val pad = Ui.dp(a, 22f)
            form.setPadding(pad, Ui.dp(a, 8f), pad, 0)
            val hint = Ui.text(a, a.getString(R.string.profiles_override_hint), 12f, R.color.app_on_surface_variant)
            hint.setPadding(0, 0, 0, Ui.dp(a, 8f))
            form.addView(hint)
            val text = Ui.input(a, "config:\n  mode: rule\nprepend-rules:\n  - DOMAIN-SUFFIX,example.com,DIRECT", false)
            text.setSingleLine(false)
            text.setInputType(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            )
            text.setMinLines(8)
            text.setGravity(Gravity.TOP or Gravity.START)
            text.setTypeface(Typeface.MONOSPACE)
            text.setText(current)
            form.addView(text, Ui.matchWidth())
            val scroll = ScrollView(a)
            scroll.addView(form)
            val dialog = AlertDialog.Builder(a)
                .setTitle(a.getString(R.string.profiles_override_title, entry.name))
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.profiles_save) { _, _ -> saveOverride(entry, text.getText().toString()) }
                .create()
            activity.track(dialog, null)
            dialog.show()
        })
    }

    private fun saveOverride(entry: Profiles.Entry, text: String) {
        if (busy) return
        val a = activity
        val file = ProfileStore.overrideFile(a, entry.id)
        val active = entry.id == profiles.active
        busy = true
        a.async<Boolean>(Work {
            val vpn = VpnCore.vpnMode(a)
            val staged = AtomicFiles.stage(file)
            try {
                if (text.isBlank()) staged.delete() else staged.writeText(text.trimEnd() + "\n")
                VpnCore.testProfile(a, ProfileStore.file(a, entry.id), if (staged.isFile()) staged else null, vpn)
                if (staged.isFile()) AtomicFiles.replace(staged, file) else file.delete()
            } finally {
                staged.delete()
            }
            if (!active) return@Work false
            VpnCore.useOverride(a, file, vpn)
            if (!Deployer.currentStatus(a).daemonRunning) return@Work false
            if (vpn) VpnCoreService.restart(a) else Deployer.restart()
            true
        }, Done { restarting: Boolean ->
            busy = false
            a.toast(a.getString(if (restarting) R.string.profile_options_restarting else R.string.profiles_override_saved))
            if (restarting) a.refreshEndpoint(Runnable { a.coreChanged() })
        }, Done { error: Exception ->
            busy = false
            val msg = a.getString(R.string.core_change_failed, MainActivity.message(error))
            profileLog(msg)
            a.showError(msg)
        })
    }

    /** What is wrong with the editor's values, or null.  */
    private fun check(values: Profiles.Entry, adding: Boolean): String? {
        val http = values.url.startsWith("http://") || values.url.startsWith("https://")
        if ((adding || !values.url.isEmpty()) && !http) return activity.getString(R.string.profiles_url_needed)
        try {
            ProfileDownload.parseHeaders(values.headers)
        } catch (e: IllegalArgumentException) {
            return activity.getString(R.string.profile_headers_invalid, e.message)
        }
        if (ProfileDownload.PROXY_CUSTOM == values.proxyMode) {
            try {
                ProfileDownload.parseProxy(values.proxy)
            } catch (e: IllegalArgumentException) {
                return activity.getString(R.string.profile_proxy_invalid, e.message)
            }
        }
        return null
    }

    /** Downloads first and lists the profile only once that worked; on failure the editor returns.  */
    private fun add(values: Profiles.Entry) {
        val entry = Profiles.Entry()
        entry.id = profiles.newId()
        val base = if (values.name.isEmpty()) Profiles.nameForUrl(values.url) else values.name
        entry.name = profiles.uniqueName(base)
        entry.url = values.url
        entry.headers = values.headers
        entry.proxyMode = values.proxyMode
        entry.proxy = values.proxy
        entry.interval = values.interval
        val first = profiles.active() == null
        download(entry, first, Runnable {
            entry.updated = System.currentTimeMillis()
            profiles.list.add(entry)
            if (first) profiles.active = entry.id
            save()
            bindList()
            if (!first) activity.toast(activity.getString(R.string.profiles_added, entry.name))
        }, Runnable { edit(null, values) })
    }

    private fun apply(entry: Profiles.Entry, values: Profiles.Entry) {
        if (!values.name.isEmpty() && values.name != entry.name) {
            entry.name = "" // so its own old name doesn't count as taken
            entry.name = profiles.uniqueName(values.name)
        }
        entry.url = values.url
        entry.headers = values.headers
        entry.proxyMode = values.proxyMode
        entry.proxy = values.proxy
        entry.interval = if (values.url.isEmpty()) 0 else values.interval
        if (save()) activity.toast(activity.getString(R.string.profiles_saved, entry.name))
        bindList()
    }

    private fun delete(entry: Profiles.Entry) {
        if (!profiles.canRemove(entry.id)) {
            activity.toast(activity.getString(R.string.profiles_delete_active))
            return
        }
        val dialog = AlertDialog.Builder(activity)
            .setMessage(activity.getString(R.string.profiles_delete_confirm, entry.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(
                R.string.profiles_delete,
                DialogInterface.OnClickListener { d: DialogInterface?, w: Int ->
                    try {
                        ProfileStore.remove(activity, profiles, entry.id)
                        ProfileAutoUpdateService.sync(activity, profiles.hasAutoUpdate())
                    } catch (e: IOException) {
                        activity.toast(MainActivity.message(e))
                    }
                    bindList()
                })
            .create()
        activity.track(dialog, null)
        dialog.show()
    }

    /** The running core's own listener, read from the controller so it matches what is open.  */
    @Throws(IOException::class)
    private fun coreProxy(api: Controller): Proxy {
        val config: JSONObject
        try {
            config = api.json("/configs")
        } catch (e: IOException) {
            throw IOException(activity.getString(R.string.profile_proxy_core_down), e)
        }
        val proxy = ProfileDownload.coreProxy(
            config.optInt("mixed-port"),
            config.optInt("port"), config.optInt("socks-port")
        )
        if (proxy == null) throw IOException(activity.getString(R.string.profile_proxy_core_no_port))
        return proxy
    }

    internal fun interface ProfileSource {
        @Throws(Exception::class)
        fun open(progress: Progress?): InputStream
    }

    /** The work of one install, given the run mode; returns the kernel's output to log.  */
    internal fun interface Installer {
        @Throws(Exception::class)
        fun run(vpn: Boolean, progress: Progress?): String?
    }

    /** Reads new content, checks it with the kernel and saves it as `store`.  */
    private fun checked(store: File, override: File?, activate: Boolean, source: ProfileSource): Installer {
        return Installer { vpn: Boolean, progress: Progress? ->
            val output: String
            source.open(progress).use { input ->
                output = VpnCore.installProfile(activity, input, vpn, store, activate, override)
            }
            if (!output.isEmpty()) profileLog(output)
            profileLog(
                activity.getString(
                    if (activate)
                        R.string.deploy_profile_written
                    else
                        R.string.profiles_stored
                )
            )
            ""
        }
    }

    /**
     * Reads a profile, checks it with the kernel and saves it as `store`. With
     * `activate` it also becomes the shared profile and a running core reloads.
     */
    private fun runInstall(
        label: String?, firstStage: Int, installer: Installer,
        activate: Boolean, done: Runnable?, failed: Runnable?
    ) {
        if (busy) return
        setBusy(true)
        profileLog!!.setText("")
        profileLog!!.setVisibility(View.GONE)
        profileLog(label + "…")
        startProgress(firstStage)
        val api = activity.api()
        val progress: Progress = object : Progress {
            override fun update(read: Long, total: Long) {
                activity.main.post(Runnable { showBytes(R.string.profile_stage_downloading, read, total) })
            }

            override fun finished(read: Long) {
                activity.main.post(Runnable {
                    showBytes(R.string.profile_stage_checking, read, read)
                    progressBar!!.setIndeterminate(true)
                })
            }
        }
        activity.async<Deployer.Status>(Work {
            // Not the vpn field: after a process restart it is still unset when a picked file returns.
            val toVpn = VpnCore.vpnMode(activity)
            installer.run(toVpn, progress)
            val status = if (toVpn) Deployer.vpnStatus(activity) else Deployer.status(activity)
            if (activate && status.daemonRunning) {
                activity.main.post(Runnable { stage(R.string.profile_stage_reloading) })
                try {
                    if (toVpn) {
                        VpnCoreService.restart(activity)
                        profileLog(activity.getString(R.string.deploy_reloaded))
                    } else {
                        val reloaded = Deployer.reloadRoot(activity, api)
                        profileLog(
                            activity.getString(
                                if (reloaded) R.string.deploy_reloaded else R.string.install_restarting
                            )
                        )
                    }
                } catch (e: Exception) {
                    profileLog(activity.getString(R.string.deploy_reload_failed, MainActivity.message(e)))
                    throw e
                }
            } else if (activate && !toVpn) {
                Deployer.refreshRootPanel(activity)
            }
            status
        }, Done { status: Deployer.Status? ->
            finishProgress(true)
            bindStatus(status!!)
            if (done != null) done.run()
            setBusy(false)
            if (activate) activity.refreshEndpoint(Runnable { activity.coreChanged() })
        }, Done { e: Exception ->
            finishProgress(false)
            val msg = activity.getString(R.string.failed, MainActivity.message(e))
            profileLog(msg)
            activity.showError(msg)
            setBusy(false)
            if (failed != null) failed.run()
        })
    }

    // Progress panel: slides in, follows the stages, then fades out on success.
    private fun buildProgress(): View? {
        val a = activity
        progressPanel = Ui.vertical(a)
        val pad = Ui.dp(a, 12f)
        progressPanel!!.setPadding(pad, Ui.dp(a, 10f), pad, Ui.dp(a, 12f))
        progressPanel!!.setBackground(Ui.rounded(Ui.color(a, R.color.app_surface_variant), Ui.dp(a, 12f).toFloat()))
        val progressRow = Ui.horizontal(a)
        progressStage = Ui.text(a, "", 13f, R.color.app_on_surface)
        progressStage!!.setTypeface(Typeface.DEFAULT_BOLD)
        progressRow.addView(Ui.single(checkNotNull(progressStage)), Ui.weight(1f))
        progressBytes = Ui.text(a, "", 12f, R.color.app_on_surface_variant)
        progressBytes!!.setTypeface(Typeface.MONOSPACE)
        progressRow.addView(progressBytes, Ui.wrap())
        progressPanel!!.addView(progressRow, Ui.matchWidth())
        progressBar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal)
        progressBar!!.setMax(1000)
        progressBar!!.setProgressTintList(ColorStateList.valueOf(Ui.color(a, R.color.app_primary)))
        progressBar!!.setIndeterminateTintList(ColorStateList.valueOf(Ui.color(a, R.color.app_primary)))
        progressBar!!.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.color(a, R.color.app_outline)))
        progressPanel!!.addView(progressBar, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        progressPanel!!.setVisibility(View.GONE)
        return progressPanel
    }

    private fun startProgress(stageRes: Int) {
        progressPanel!!.animate().cancel()
        progressStage!!.setTextColor(Ui.color(activity, R.color.app_on_surface))
        progressBar!!.setProgressTintList(ColorStateList.valueOf(Ui.color(activity, R.color.app_primary)))
        progressBar!!.setIndeterminate(true)
        progressBar!!.setProgress(0)
        progressBytes!!.setText("")
        progressStage!!.setText(stageRes)
        if (progressPanel!!.getVisibility() != View.VISIBLE) {
            progressPanel!!.setAlpha(0f)
            progressPanel!!.setTranslationY(-Ui.dp(activity, 6f).toFloat())
            progressPanel!!.setVisibility(View.VISIBLE)
        }
        progressPanel!!.animate().alpha(1f).translationY(0f).setDuration(Motion.BASE).start()
    }

    private fun stage(stageRes: Int) {
        progressStage!!.setText(stageRes)
        progressStage!!.setAlpha(0.3f)
        progressStage!!.animate().alpha(1f).setDuration(Motion.FAST).start()
        progressBar!!.setIndeterminate(true)
    }

    private fun showBytes(stageRes: Int, read: Long, total: Long) {
        if (!activity.getString(stageRes).contentEquals(progressStage!!.getText())) stage(stageRes)
        if (total > 0) {
            progressBar!!.setIndeterminate(false)
            progressBar!!.setProgress(min(1000, read * 1000 / total).toInt(), true)
            progressBytes!!.setText(activity.getString(R.string.profile_bytes_of, Ui.bytes(read), Ui.bytes(total)))
        } else {
            progressBar!!.setIndeterminate(true)
            progressBytes!!.setText(Ui.bytes(read))
        }
    }

    private fun finishProgress(ok: Boolean) {
        val color = Ui.color(activity, if (ok) R.color.app_good else R.color.app_error)
        progressBar!!.setProgressTintList(ColorStateList.valueOf(color))
        progressStage!!.setTextColor(color)
        stage(if (ok) R.string.profile_stage_done else R.string.profile_stage_failed)
        progressBar!!.setIndeterminate(false) // stage() switched it back to indeterminate
        progressBar!!.setProgress(1000, true)
        if (!ok) return  // The failure stays until the next attempt; the log says why.

        progressPanel!!.animate().alpha(0f).translationY(-Ui.dp(activity, 6f).toFloat()).setStartDelay(1600)
            .setDuration(Motion.BASE).withEndAction(Runnable {
                progressPanel!!.setVisibility(View.GONE)
                progressPanel!!.animate().setStartDelay(0)
            }).start()
    }

    // ----- Compatibility --------------------------------------------------------------------
    private fun buildProfileOptions(): View {
        val card = Ui.card(activity)
        card.addView(Ui.cardTitle(activity, R.drawable.ic_tune, activity.getString(R.string.profile_options_title)))
        profileDefaults = Ui.switchRow(activity, activity.getString(R.string.profile_defaults))
        profileDefaults!!.setChecked(VpnCore.compatibilityDefaults(activity))
        profileDefaults!!.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            if (bindingOptions) return@OnCheckedChangeListener
            Ui.setEnabled(checkNotNull(profileDefaults), false)
            ProfileOptions.change(activity, "defaults", checked, Runnable { this.bindOptions() })
        })
        card.addView(profileDefaults, Ui.matchWidth())
        card.addView(
            Ui.text(
                activity, activity.getString(R.string.profile_defaults_hint),
                12f, R.color.app_on_surface_variant
            )
        )
        return card
    }

    private fun bindOptions() {
        Ui.setEnabled(checkNotNull(profileDefaults), !ProfileOptions.busy())
        bindingOptions = true
        profileDefaults!!.setChecked(VpnCore.compatibilityDefaults(activity))
        bindingOptions = false
    }

    companion object {
        private const val DEFAULT_INTERVAL = 24
        private val INTERVALS = intArrayOf(6, 12, 24, 72)
    }
}
