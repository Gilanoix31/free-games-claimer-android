package com.antigem.fgc;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Small JSON database mirroring the shape of free-games-claimer's data/*.json:
 * a per-store account record, a list of claims, and a flat activity history.
 *
 * Kept in the app's private files directory; sessions themselves live in the
 * WebView cookie store and never leave the device.
 */
public final class AppDb {

    private static final String TAG = "FgcDb";
    private static final String FILE = "fgc.json";
    private static final int MAX_HISTORY = 400;

    private static AppDb instance;

    private final Context context;
    private final File file;
    private JSONObject data;

    public static synchronized AppDb get(Context context) {
        if (instance == null) instance = new AppDb(context.getApplicationContext());
        return instance;
    }

    private AppDb(Context context) {
        this.context = context;
        this.file = new File(context.getFilesDir(), FILE);
        load();
    }

    private synchronized void load() {
        data = new JSONObject();
        if (file.exists()) {
            try (InputStream in = new java.io.FileInputStream(file)) {
                byte[] buf = new byte[(int) file.length()];
                int read = 0;
                while (read < buf.length) {
                    int n = in.read(buf, read, buf.length - read);
                    if (n < 0) break;
                    read += n;
                }
                data = new JSONObject(new String(buf, 0, read, StandardCharsets.UTF_8));
            } catch (Exception e) {
                Log.w(TAG, "Could not read database; starting fresh", e);
            }
        }
        if (!data.has("accounts")) {
            try { data.put("accounts", new JSONObject()); } catch (Exception ignored) { }
        }
        if (!data.has("history")) {
            try { data.put("history", new JSONArray()); } catch (Exception ignored) { }
        }
        if (!data.has("claims")) {
            try { data.put("claims", new JSONObject()); } catch (Exception ignored) { }
        }
    }

    private synchronized void save() {
        try {
            File tmp = new File(file.getParentFile(), FILE + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data.toString(2).getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(file);
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not save database", e);
        }
    }

    // ------------------------------------------------------------------ reads

    public synchronized JSONObject account(Store store) {
        JSONObject accounts = data.optJSONObject("accounts");
        JSONObject a = accounts == null ? null : accounts.optJSONObject(store.key);
        return a == null ? new JSONObject() : a;
    }

    public synchronized JSONArray history() {
        JSONArray arr = data.optJSONArray("history");
        return arr == null ? new JSONArray() : arr;
    }

    public synchronized JSONArray recent(int limit) {
        JSONArray all = history();
        JSONArray out = new JSONArray();
        for (int i = all.length() - 1; i >= 0 && out.length() < limit; i--) {
            JSONObject o = all.optJSONObject(i);
            if (o != null) out.put(o);
        }
        return out;
    }

    public synchronized String export() {
        try {
            return data.toString(2);
        } catch (Exception e) {
            return "{}";
        }
    }

    // ----------------------------------------------------------------- writes

    public synchronized void setLogin(Store store, boolean loggedIn, String user) {
        JSONObject accounts = data.optJSONObject("accounts");
        if (accounts == null) {
            accounts = new JSONObject();
            try { data.put("accounts", accounts); } catch (Exception ignored) { }
        }
        try {
            JSONObject a = accounts.optJSONObject(store.key);
            if (a == null) a = new JSONObject();
            a.put("login", loggedIn);
            if (user != null && !user.isEmpty()) a.put("user", user);
           a.put("checked", System.currentTimeMillis());
            accounts.put(store.key, a);
        } catch (Exception ignored) { }
        save();
    }

    public synchronized void setLastRun(Store store, String status, String message) {
        JSONObject accounts = data.optJSONObject("accounts");
        if (accounts == null) {
            accounts = new JSONObject();
            try { data.put("accounts", accounts); } catch (Exception ignored) { }
        }
        try {
            JSONObject a = accounts.optJSONObject(store.key);
            if (a == null) a = new JSONObject();
            a.put("lastRun", System.currentTimeMillis());
            a.put("lastStatus", status == null ? "" : status);
            a.put("lastMessage", message == null ? "" : message);
            accounts.put(store.key, a);
        } catch (Exception ignored) { }
        save();
    }

    /** Adds one claimed game to history and to the per-store claims map. */
    public synchronized void addGame(Store store, String title, String url, String status, String code) {
        long now = System.currentTimeMillis();

        JSONArray hist = data.optJSONArray("history");
        if (hist == null) {
            hist = new JSONArray();
            try { data.put("history", hist); } catch (Exception ignored) { }
        }

        boolean duplicate = false;
        if (hist.length() > 0) {
            JSONObject last = hist.optJSONObject(hist.length() - 1);
            if (last != null && store.key.equals(last.optString("store"))
                    && title.equals(last.optString("title"))
                    && status.equals(last.optString("status"))
                    && now - last.optLong("ts") < 12L * 60 * 60 * 1000) {
                duplicate = true;
            }
        }

        if (!duplicate) {
            try {
                JSONObject entry = new JSONObject();
                entry.put("ts", now);
                entry.put("store", store.key);
                entry.put("title", title == null ? "" : title);
                entry.put("url", url == null ? "" : url);
                entry.put("status", status == null ? "" : status);
                entry.put("code", code == null ? "" : code);
                hist.put(entry);
                while (hist.length() > MAX_HISTORY) hist.remove(0);
            } catch (Exception ignored) { }
        }

        try {
            JSONObject claims = data.optJSONObject("claims");
            if (claims == null) claims = new JSONObject();
            JSONObject storeClaims = claims.optJSONObject(store.key);
            if (storeClaims == null) storeClaims = new JSONObject();
            String key = (url == null || url.isEmpty()) ? title : url;
            JSONObject game = storeClaims.optJSONObject(key);
            if (game == null) game = new JSONObject();
            game.put("title", title == null ? "" : title);
            game.put("url", url == null ? "" : url);
            game.put("time", now);
            if (status != null && !status.isEmpty()) game.put("status", status);
            if (code != null && !code.isEmpty()) game.put("code", code);
            storeClaims.put(key, game);
            claims.put(store.key, storeClaims);
            data.put("claims", claims);
        } catch (Exception ignored) { }

        save();
    }

    public synchronized void clearHistory() {
        try {
            data.put("history", new JSONArray());
            data.put("claims", new JSONObject());
        } catch (Exception ignored) { }
        save();
    }

    public synchronized void clearAccounts() {
        try {
            data.put("accounts", new JSONObject());
        } catch (Exception ignored) { }
        save();
    }

    public static String formatTime(long ts) {
        if (ts <= 0) return "";
        SimpleDateFormat fmt = new SimpleDateFormat("MMM d, HH:mm", Locale.getDefault());
        return fmt.format(new Date(ts));
    }

    public static String today() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
    }
}
