package cz.peki.web;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Záloha a obnova do jednoho souboru (JSON): nastavení, oblíbené, velikost písma po webech a oprávnění webů.
 * Historie, cookies a rozšíření (mají vlastní zálohu, např. uBO) se nezálohují.
 * Formát je stejný jako u PBrowseru nad WebView – jde obnovit i jeho záloha (filtry a skripty se přeskočí).
 */
final class Backup {
    private static final String[] PREFS = {"settings", "zoom", "home", "perms"};

    private Backup() {
    }

    static String export(Context c) throws Exception {
        JSONObject root = new JSONObject();
        root.put("app", "PBrowser");
        root.put("format", 1);
        root.put("created", System.currentTimeMillis());

        JSONObject prefs = new JSONObject();
        for (String name : PREFS) prefs.put(name, dump(c.getSharedPreferences(name, Context.MODE_PRIVATE)));
        root.put("prefs", prefs);

        root.put("bookmarks", Bookmarks.get(c).tree(Bookmarks.ROOT));

        return root.toString(1);
    }

    /** Obnoví zálohu. Aplikace se pak musí spustit znovu (načte nová nastavení). */
    static void restore(Context c, String json) throws Exception {
        JSONObject root = new JSONObject(json);
        if (!"PBrowser".equals(root.optString("app"))) throw new IOException("Tohle není záloha PBrowseru");

        JSONObject prefs = root.optJSONObject("prefs");
        if (prefs != null) {
            for (String name : PREFS) {
                JSONObject p = prefs.optJSONObject(name);
                if (p != null) load(c.getSharedPreferences(name, Context.MODE_PRIVATE), p);
            }
        }
        JSONArray bm = root.optJSONArray("bookmarks");
        if (bm != null) Bookmarks.get(c).importTree(bm, Bookmarks.ROOT);
    }

    // ------------------------------------------------------------------ SharedPreferences ↔ JSON (s typy)

    private static JSONObject dump(SharedPreferences sp) throws Exception {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            Object v = e.getValue();
            JSONObject t = new JSONObject();
            if (v instanceof Boolean) t.put("b", v);
            else if (v instanceof Integer) t.put("i", v);
            else if (v instanceof Long) t.put("l", v);
            else if (v instanceof Float) t.put("f", ((Float) v).doubleValue());
            else if (v instanceof String) t.put("s", v);
            else if (v instanceof Set) t.put("set", new JSONArray((Set<?>) v));
            else continue;
            o.put(e.getKey(), t);
        }
        return o;
    }

    private static void load(SharedPreferences sp, JSONObject o) throws Exception {
        SharedPreferences.Editor ed = sp.edit().clear();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject t = o.getJSONObject(k);
            if (t.has("b")) ed.putBoolean(k, t.getBoolean("b"));
            else if (t.has("i")) ed.putInt(k, t.getInt("i"));
            else if (t.has("l")) ed.putLong(k, t.getLong("l"));
            else if (t.has("f")) ed.putFloat(k, (float) t.getDouble("f"));
            else if (t.has("s")) ed.putString(k, t.getString("s"));
            else if (t.has("set")) {
                JSONArray a = t.getJSONArray("set");
                java.util.HashSet<String> set = new java.util.HashSet<>();
                for (int i = 0; i < a.length(); i++) set.add(a.getString(i));
                ed.putStringSet(k, set);
            }
        }
        ed.commit();
    }

    private static String safe(String name) {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String read(File f) {
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        } catch (IOException e) {
            return null;
        }
    }

    private static void write(File f, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
