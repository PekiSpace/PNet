package cz.peki.web;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Seznamy filtrů: odběry z adresy (aplikace si je sama stahuje a aktualizuje) a seznamy ze souboru.
 * Stažené seznamy leží v soukromé složce aplikace, pravidla se drží v paměti.
 */
final class Filters {
    static final class Sub {
        String id;
        String name;
        String url;        // null = ze souboru
        boolean enabled;
        long updated;
        int rules;
        String error;
    }

    /** Výchozí odběry při prvním spuštění. */
    private static final String[][] DEFAULTS = {
            {"easylist", "EasyList", "https://easylist.to/easylist/easylist.txt"},
            {"easyprivacy", "EasyPrivacy (sledování)", "https://easylist.to/easylist/easyprivacy.txt"},
            {"czsk", "EasyList Czech and Slovak", "https://raw.githubusercontent.com/tomasko126/easylistczechandslovak/master/filters.txt"},
    };
    private static final long UPDATE_EVERY = 4L * 24 * 60 * 60 * 1000;   // jako „Expires: 4 days“ u EasyListu

    private static Filters instance;

    static synchronized Filters get(Context c) {
        if (instance == null) instance = new Filters(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final File dir;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Sub> lists = new ArrayList<>();
    private final Set<String> siteOff = new HashSet<>();
    private volatile Set<String> siteOffSnapshot = new HashSet<>();
    private volatile FilterRules rules = FilterRules.EMPTY;
    private volatile boolean enabled;
    private volatile boolean busy;

    private Filters(Context c) {
        ctx = c;
        prefs = c.getSharedPreferences("filters", Context.MODE_PRIVATE);
        dir = new File(c.getFilesDir(), "filters");
        dir.mkdirs();
        enabled = prefs.getBoolean("enabled", true);
        siteOff.addAll(prefs.getStringSet("site_off", new HashSet<>()));
        siteOffSnapshot = new HashSet<>(siteOff);
        load();
        worker.execute(this::rebuild);
    }

    // ------------------------------------------------------------------ dotazy z WebView (běží mimo hlavní vlákno)

    boolean blocks(String host, String pageHost) {
        if (!enabled || host == null) return false;
        if (pageHost != null && FilterRules.matches(siteOffSnapshot, pageHost)) return false;
        return rules.blocks(host, pageHost);
    }

    // ------------------------------------------------------------------ nastavení

    boolean isEnabled() {
        return enabled;
    }

    void setEnabled(boolean on) {
        enabled = on;
        prefs.edit().putBoolean("enabled", on).apply();
    }

    synchronized boolean isSiteOff(String host) {
        return host != null && siteOff.contains(host);
    }

    synchronized void setSiteOff(String host, boolean off) {
        if (host == null) return;
        if (off) siteOff.add(host);
        else siteOff.remove(host);
        siteOffSnapshot = new HashSet<>(siteOff);
        prefs.edit().putStringSet("site_off", new HashSet<>(siteOff)).apply();
    }

    synchronized List<Sub> lists() {
        return new ArrayList<>(lists);
    }

    int ruleCount() {
        return rules.size();
    }

    boolean isBusy() {
        return busy;
    }

    synchronized void setListEnabled(String id, boolean on) {
        Sub l = find(id);
        if (l == null) return;
        l.enabled = on;
        save();
        worker.execute(this::rebuild);
    }

    synchronized void remove(String id) {
        Sub l = find(id);
        if (l == null) return;
        lists.remove(l);
        new File(dir, id + ".txt").delete();
        save();
        worker.execute(this::rebuild);
    }

    // ------------------------------------------------------------------ přidávání a aktualizace

    /** Přidá odběr z adresy a hned ho stáhne. */
    void addUrl(String url, Runnable done) {
        Sub l = new Sub();
        l.id = UUID.randomUUID().toString();
        l.url = url.trim();
        l.name = Uri.parse(l.url).getLastPathSegment();
        if (l.name == null) l.name = l.url;
        l.enabled = true;
        synchronized (this) {
            lists.add(l);
            save();
        }
        worker.execute(() -> {
            busy = true;
            download(l);
            rebuild();
            busy = false;
            main.post(done);
        });
    }

    /** Zkopíruje vybraný soubor k sobě (nemusí pak zůstat v telefonu). */
    void addFile(Uri uri, String name, Runnable done) {
        worker.execute(() -> {
            busy = true;
            Sub l = new Sub();
            l.id = UUID.randomUUID().toString();
            l.name = name != null ? name : "Vlastní filtr";
            l.enabled = true;
            try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("nelze otevřít");
                writeFile(new File(dir, l.id + ".txt"), in);
                l.updated = System.currentTimeMillis();
            } catch (IOException e) {
                l.error = "Soubor nejde načíst";
            }
            synchronized (this) {
                lists.add(l);
                save();
            }
            rebuild();
            busy = false;
            main.post(done);
        });
    }

    /** Aktualizuje zastaralé odběry (při spuštění). */
    void updateIfOld() {
        if (!enabled) return;
        long now = System.currentTimeMillis();
        boolean old = false;
        synchronized (this) {
            for (Sub l : lists) if (l.enabled && l.url != null && now - l.updated > UPDATE_EVERY) old = true;
        }
        if (old) updateAll(false, null);
    }

    /** Stáhne odběry znovu; {@code force} = všechny, jinak jen zastaralé. */
    void updateAll(boolean force, Runnable done) {
        worker.execute(() -> {
            busy = true;
            long now = System.currentTimeMillis();
            for (Sub l : lists()) {
                if (l.url == null || !l.enabled) continue;
                if (force || now - l.updated > UPDATE_EVERY) download(l);
            }
            rebuild();
            busy = false;
            if (done != null) main.post(done);
        });
    }

    private void download(Sub l) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(l.url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            File tmp = new File(dir, l.id + ".tmp");
            try (InputStream in = c.getInputStream()) {
                writeFile(tmp, in);
            }
            File dst = new File(dir, l.id + ".txt");
            if (!tmp.renameTo(dst)) {
                dst.delete();
                tmp.renameTo(dst);
            }
            synchronized (this) {
                l.updated = System.currentTimeMillis();
                l.error = null;
                save();
            }
        } catch (Exception e) {
            synchronized (this) {
                l.error = "Stažení selhalo" + (e.getMessage() != null ? ": " + e.getMessage() : "");
                save();
            }
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Znovu sestaví pravidla ze všech zapnutých seznamů. */
    private void rebuild() {
        FilterRules r = new FilterRules();
        for (Sub l : lists()) {
            if (!l.enabled) continue;
            File f = new File(dir, l.id + ".txt");
            if (!f.exists()) continue;
            int n;
            try (InputStreamReader in = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) {
                n = r.add(in);
            } catch (IOException e) {
                n = 0;
            }
            synchronized (this) {
                l.rules = n;
            }
        }
        synchronized (this) {
            save();
        }
        rules = r;
    }

    // ------------------------------------------------------------------ uložení seznamů

    private Sub find(String id) {
        for (Sub l : lists) if (l.id.equals(id)) return l;
        return null;
    }

    private void load() {
        String json = prefs.getString("lists", null);
        if (json == null) {
            for (String[] d : DEFAULTS) {
                Sub l = new Sub();
                l.id = d[0];
                l.name = d[1];
                l.url = d[2];
                l.enabled = true;
                lists.add(l);
            }
            save();
            return;
        }
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Sub l = new Sub();
                l.id = o.getString("id");
                l.name = o.optString("name", "");
                l.url = o.isNull("url") ? null : o.optString("url", null);
                l.enabled = o.optBoolean("enabled", true);
                l.updated = o.optLong("updated", 0);
                l.rules = o.optInt("rules", 0);
                l.error = o.isNull("error") ? null : o.optString("error", null);
                lists.add(l);
            }
        } catch (JSONException ignored) {
        }
    }

    private void save() {
        JSONArray a = new JSONArray();
        try {
            for (Sub l : lists) {
                JSONObject o = new JSONObject();
                o.put("id", l.id);
                o.put("name", l.name);
                o.put("url", l.url == null ? JSONObject.NULL : l.url);
                o.put("enabled", l.enabled);
                o.put("updated", l.updated);
                o.put("rules", l.rules);
                o.put("error", l.error == null ? JSONObject.NULL : l.error);
                a.put(o);
            }
        } catch (JSONException ignored) {
        }
        prefs.edit().putString("lists", a.toString()).apply();
    }

    private static void writeFile(File f, InputStream in) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
}
