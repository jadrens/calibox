package dev.mihomod.bridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import dev.mihomod.bridge.AtomicFiles;
import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;

/**
 * Saved profiles on disk: files/profiles/profiles.json for the list and one YAML per profile,
 * in device-protected storage like the shared profile. Headers can hold tokens, so the list
 * stays in the app's private storage and is never logged.
 */
final class ProfileStore {
    private ProfileStore() {}

    static File dir(Context context) {
        return new File(context.createDeviceProtectedStorageContext().getFilesDir(), "profiles");
    }

    static File file(Context context, String id) { return new File(dir(context), id + ".yaml"); }

    private static File index(Context context) { return new File(dir(context), "profiles.json"); }

    /**
     * Reads the list. A profile already installed (from before there were several, or put there
     * by the root migration) is adopted as the profile in use, with the old subscription settings.
     */
    static synchronized Profiles load(Context context) throws IOException {
        Profiles profiles = read(context);
        File shared = VpnCore.profile(context);
        if (profiles.active() == null && shared.isFile()) adopt(context, profiles, shared);
        return profiles;
    }

    static synchronized void save(Context context, Profiles profiles) throws IOException {
        File dir = dir(context);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(dir.getPath());
        JSONArray list = new JSONArray();
        try {
            for (Profiles.Entry entry : profiles.list) {
                list.put(new JSONObject()
                        .put("id", entry.id)
                        .put("name", entry.name)
                        .put("url", entry.url)
                        .put("headers", entry.headers)
                        .put("proxyMode", entry.proxyMode)
                        .put("proxy", entry.proxy)
                        .put("updated", entry.updated));
            }
            AtomicFiles.write(index(context), new JSONObject().put("version", 1)
                    .put("active", profiles.active).put("profiles", list).toString(2));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Deletes a profile that is not in use, with its file and backup. */
    static synchronized void remove(Context context, Profiles profiles, String id) throws IOException {
        profiles.remove(id);
        save(context, profiles);
        File file = file(context, id);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        //noinspection ResultOfMethodCallIgnored
        new File(file.getPath() + ".bak").delete();
    }

    private static Profiles read(Context context) throws IOException {
        Profiles profiles = new Profiles();
        File index = index(context);
        if (!index.isFile()) return profiles;
        try (InputStream input = new FileInputStream(index)) {
            byte[] bytes = new byte[(int) Math.min(index.length(), 4 * 1024 * 1024)];
            int read = 0;
            while (read < bytes.length) {
                int count = input.read(bytes, read, bytes.length - read);
                if (count < 0) break;
                read += count;
            }
            JSONObject root = new JSONObject(new String(bytes, 0, read, StandardCharsets.UTF_8));
            JSONArray list = root.optJSONArray("profiles");
            for (int i = 0; list != null && i < list.length(); i++) {
                JSONObject item = list.getJSONObject(i);
                Profiles.Entry entry = new Profiles.Entry();
                entry.id = item.getString("id");
                entry.name = item.optString("name", entry.id);
                entry.url = item.optString("url", "");
                entry.headers = item.optString("headers", "");
                entry.proxyMode = item.optString("proxyMode", ProfileDownload.PROXY_DIRECT);
                entry.proxy = item.optString("proxy", "");
                entry.updated = item.optLong("updated", 0);
                // A list entry whose file is gone (cleared storage) is dropped rather than shown.
                if (file(context, entry.id).isFile()) profiles.list.add(entry);
            }
            String active = root.optString("active", "");
            profiles.active = profiles.get(active) != null ? active : "";
        } catch (JSONException e) {
            throw new IOException(context.getString(R.string.profiles_index_broken), e);
        }
        return profiles;
    }

    private static void adopt(Context context, Profiles profiles, File shared) throws IOException {
        SharedPreferences prefs = Prefs.get(context);
        String url = prefs.getString(Prefs.SUBSCRIPTION, "");
        String name = Profiles.nameForUrl(url);
        Profiles.Entry entry = profiles.add(name.isEmpty()
                ? context.getString(R.string.profiles_default_name) : name, url);
        entry.headers = prefs.getString(Prefs.SUBSCRIPTION_HEADERS, "");
        entry.proxyMode = prefs.getString(Prefs.SUBSCRIPTION_PROXY_MODE, ProfileDownload.PROXY_DIRECT);
        entry.proxy = prefs.getString(Prefs.SUBSCRIPTION_PROXY, "");
        entry.updated = prefs.getLong(Prefs.SUBSCRIPTION_UPDATED, shared.lastModified());
        copy(shared, file(context, entry.id));
        profiles.active = entry.id;
        save(context, profiles);
        // The settings now belong to the adopted profile.
        prefs.edit().remove(Prefs.SUBSCRIPTION).remove(Prefs.SUBSCRIPTION_HEADERS)
                .remove(Prefs.SUBSCRIPTION_PROXY_MODE).remove(Prefs.SUBSCRIPTION_PROXY)
                .remove(Prefs.SUBSCRIPTION_UPDATED).apply();
    }

    static void copy(File from, File to) throws IOException {
        File dir = to.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException(dir.getPath());
        File staged = AtomicFiles.stage(to);
        try (InputStream input = new FileInputStream(from);
             FileOutputStream output = new FileOutputStream(staged)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.getFD().sync();
        }
        AtomicFiles.replace(staged, to);
    }
}
