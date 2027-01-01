package com.rov3r.extension.vsco;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/** Local, account-scoped history. Call from the history worker, not the UI thread. */
final class RecentProfileHistory {
    static final int LIMIT = 20;
    private static final int MAX_THUMBNAIL = 24 * 1024;
    private static final int MAX_FILE = 800 * 1024;

    static final class Entry {
        final String id;
        final String username;
        final String name;
        final byte[] avatar;

        Entry(String id, String username, String name, byte[] avatar) {
            this.id = id;
            this.username = username;
            this.name = name;
            this.avatar = avatar != null && avatar.length <= MAX_THUMBNAIL ? avatar : null;
        }
    }

    private RecentProfileHistory() {}

    private static boolean contains(List<Entry> entries, String id) {
        for (Entry entry : entries) if (entry.id.equals(id)) return true;
        return false;
    }

    private static void removeId(List<Entry> entries, String id) {
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).id.equals(id)) entries.remove(i);
        }
    }

    private static boolean valid(String value, int max) {
        return value != null && !value.trim().isEmpty() && value.length() <= max;
    }

    private static AtomicFile file(Context context, String owner) throws Exception {
        if (!valid(owner, 128)) throw new IllegalArgumentException();
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(owner.getBytes(StandardCharsets.UTF_8));
        StringBuilder key = new StringBuilder();
        for (byte b : hash) key.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "rov3r_recent_" + key + ".json"));
    }

    static synchronized List<Entry> read(Context context, String owner) {
        List<Entry> entries = new ArrayList<>();
        try {
            AtomicFile file = file(context, owner);
            if (!file.getBaseFile().exists() && !new File(file.getBaseFile().getPath() + ".bak").exists()) {
                return entries;
            }
            if (file.getBaseFile().length() > MAX_FILE) return entries;
            byte[] bytes = file.readFully();
            if (bytes.length > MAX_FILE) return entries;
            JSONArray array = new JSONArray(new String(bytes, StandardCharsets.UTF_8));
            for (int i = 0; i < array.length() && entries.size() < LIMIT; i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id");
                String username = item.optString("username");
                String name = item.optString("name");
                if (!valid(id, 128) || !valid(username, 128) || name.length() > 256
                    || contains(entries, id)) continue;
                String encoded = item.optString("avatar");
                byte[] avatar = null;
                if (encoded.length() <= MAX_THUMBNAIL * 2) {
                    try { avatar = Base64.decode(encoded, Base64.NO_WRAP); }
                    catch (IllegalArgumentException ignored) {}
                }
                entries.add(new Entry(id, username, name, avatar));
            }
        } catch (Exception ignored) {
            // Do not expose IDs, names or file contents in logs.
        }
        return entries;
    }

    static synchronized void record(Context context, String owner, String id,
                                    String username, String name, byte[] avatar) {
        if (!valid(owner, 128) || !valid(id, 128) || !valid(username, 128)) return;
        List<Entry> entries = read(context, owner);
        moveToFront(entries, id, username, name, avatar);
        write(context, owner, entries);
    }

    static void moveToFront(List<Entry> entries, String id, String username, String name, byte[] avatar) {
        Entry previous = null;
        for (Entry entry : entries) if (entry.id.equals(id)) previous = entry;
        removeId(entries, id);
        entries.add(0, new Entry(id, username, name != null && name.length() <= 256 ? name : "",
            avatar != null ? avatar : previous == null ? null : previous.avatar));
        if (entries.size() > LIMIT) entries.subList(LIMIT, entries.size()).clear();
    }

    static synchronized void remove(Context context, String owner, String id) {
        List<Entry> entries = read(context, owner);
        removeId(entries, id);
        write(context, owner, entries);
    }

    static synchronized void clear(Context context, String owner) {
        try { file(context, owner).delete(); } catch (Exception ignored) {}
    }

    private static void write(Context context, String owner, List<Entry> entries) {
        AtomicFile target = null;
        FileOutputStream stream = null;
        try {
            target = file(context, owner);
            JSONArray array = new JSONArray();
            for (Entry entry : entries) {
                JSONObject item = new JSONObject();
                item.put("id", entry.id);
                item.put("username", entry.username);
                item.put("name", entry.name);
                if (entry.avatar != null) item.put("avatar", Base64.encodeToString(entry.avatar, Base64.NO_WRAP));
                array.put(item);
            }
            byte[] data = array.toString().getBytes(StandardCharsets.UTF_8);
            if (data.length > MAX_FILE) return;
            stream = target.startWrite();
            stream.write(data);
            target.finishWrite(stream);
        } catch (Exception ignored) {
            if (target != null && stream != null) target.failWrite(stream);
        }
    }
}
