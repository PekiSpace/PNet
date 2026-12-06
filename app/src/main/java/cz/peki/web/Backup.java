package cz.peki.web;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Záloha a obnova do jednoho souboru (JSON): nastavení, oblíbené, velikost písma po webech, oprávnění webů, schované prvky a blokování po webech.
 * Historie, cookies a rozšíření (mají vlastní zálohu, např. uBO) se nezálohují.
 * Jde obnovit i záloha z dřívějšího PBrowseru (i z verze nad WebView – filtry a skripty se přeskočí).
 */
final class Backup {
    private static final String[] PREFS = {"settings", "zoom", "perms", "hidden", "adsites"};

    private Backup() {
    }

    static String export(Context c) throws Exception {
        JSONObject root = new JSONObject();
        root.put("app", "PNet");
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
        String app = root.optString("app");
        if (!"PNet".equals(app) && !"PBrowser".equals(app)) throw new IOException("Tohle není záloha PNetu");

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
            if (vaultKey(e.getKey())) continue;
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

    /** Stav hesel (zámek, seznam webů) patří k souboru hesel v telefonu – do zálohy nastavení nepatří. */
    private static boolean vaultKey(String k) {
        return k.startsWith("pw_") && !k.equals(Prefs.PW_SAVE);
    }

    private static void load(SharedPreferences sp, JSONObject o) throws Exception {
        Map<String, ?> before = sp.getAll();
        SharedPreferences.Editor ed = sp.edit().clear();
        for (Map.Entry<String, ?> e : before.entrySet()) {
            if (!vaultKey(e.getKey())) continue;
            Object v = e.getValue();
            if (v instanceof Boolean) ed.putBoolean(e.getKey(), (Boolean) v);
            else if (v instanceof Set) {
                java.util.HashSet<String> set = new java.util.HashSet<>();
                for (Object x : (Set<?>) v) set.add(String.valueOf(x));
                ed.putStringSet(e.getKey(), set);
            }
        }
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            if (vaultKey(k)) continue;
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
}
