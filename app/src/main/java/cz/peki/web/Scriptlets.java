package cz.peki.web;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Skriptlety a náhradní zdroje z uBlock Origin (© Raymond Hill a přispěvatelé, GPLv3),
 * přibalené v assets/ubo (vytváří je tools/build-scriptlets.mjs).
 */
final class Scriptlets {
    private static final class Entry {
        String fn;
        String code;
        String[] deps;
    }

    private static Scriptlets instance;

    static synchronized Scriptlets get(Context c) {
        if (instance == null) instance = new Scriptlets(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final Map<String, Entry> entries = new HashMap<>();
    private final Map<String, String> aliases = new HashMap<>();
    private final Map<String, String> redirects = new HashMap<>();
    private final Map<String, byte[]> redirectCache = new java.util.concurrent.ConcurrentHashMap<>();

    private Scriptlets(Context c) {
        ctx = c;
        try {
            JSONObject root = new JSONObject(readAsset("ubo/scriptlets.json"));
            JSONObject s = root.getJSONObject("scriptlets");
            Iterator<String> it = s.keys();
            while (it.hasNext()) {
                String name = it.next();
                JSONObject o = s.getJSONObject(name);
                Entry e = new Entry();
                e.fn = o.getString("fn");
                e.code = o.getString("code");
                JSONArray d = o.optJSONArray("deps");
                e.deps = new String[d == null ? 0 : d.length()];
                for (int i = 0; i < e.deps.length; i++) e.deps[i] = d.getString(i);
                entries.put(name, e);
                aliases.put(name, name);
                JSONArray a = o.optJSONArray("aliases");
                if (a != null) for (int i = 0; i < a.length(); i++) aliases.put(a.getString(i), name);
            }
            JSONObject r = root.optJSONObject("redirects");
            if (r != null) {
                Iterator<String> ri = r.keys();
                while (ri.hasNext()) {
                    String k = ri.next();
                    redirects.put(k, r.getString(k));
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** „set“ / „set-constant“ / „set-constant.js“ → kanonický název, nebo null. */
    String canonical(String name) {
        if (name == null) return null;
        if (!name.endsWith(".js") && !name.endsWith(".fn")) name = name + ".js";
        return aliases.get(name);
    }

    /**
     * Knihovna pro stránku: všechny potřebné funkce (i závislosti) a objekt {@code __F}
     * s mapou kanonický název → funkce.
     */
    String library(Set<String> used) {
        Map<String, String> code = new LinkedHashMap<>();
        StringBuilder map = new StringBuilder("var __F={");
        ArrayDeque<String> queue = new ArrayDeque<>();
        boolean first = true;
        for (String u : used) {
            String c = canonical(u);
            if (c == null) continue;
            Entry e = entries.get(c);
            if (e == null) continue;
            if (!first) map.append(',');
            first = false;
            map.append(FilterEngine.jsonString(c)).append(':').append(e.fn);
            queue.add(c);
        }
        map.append("};\n");
        while (!queue.isEmpty()) {
            String n = queue.poll();
            if (code.containsKey(n)) continue;
            Entry e = entries.get(n);
            if (e == null) continue;
            code.put(n, e.code);
            for (String d : e.deps) if (!code.containsKey(d)) queue.add(d);
        }
        StringBuilder out = new StringBuilder("const scriptletGlobals={};const $SCRIPTLET_GLOBALS$=scriptletGlobals;\n");
        for (String c : code.values()) out.append(c).append('\n');
        return out.append(map).toString();
    }

    /** Náhradní obsah pro $redirect=… (falešná knihovna, prázdný obrázek …), nebo null. */
    byte[] redirect(String name) {
        if (name == null) return null;
        int colon = name.lastIndexOf(':');       // „noop.js:5“ = priorita
        if (colon > 0) name = name.substring(0, colon);
        String file = redirects.get(name);
        if (file == null) return null;
        byte[] cached = redirectCache.get(file);
        if (cached != null) return cached;
        try (InputStream in = ctx.getAssets().open("ubo/war/" + file)) {
            byte[] b = readAll(in);
            redirectCache.put(file, b);
            return b;
        } catch (IOException e) {
            return null;
        }
    }

    static String mimeFor(String name) {
        if (name == null) return "text/plain";
        int colon = name.lastIndexOf(':');
        if (colon > 0) name = name.substring(0, colon);
        if (name.endsWith(".js") || name.equals("noopjs")) return "application/javascript";
        if (name.endsWith(".gif")) return "image/gif";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".css") || name.equals("noopcss")) return "text/css";
        if (name.endsWith(".html") || name.equals("noopframe")) return "text/html";
        if (name.endsWith(".json")) return "application/json";
        if (name.endsWith(".xml")) return "application/xml";
        if (name.endsWith(".mp3") || name.startsWith("noopmp3")) return "audio/mpeg";
        if (name.endsWith(".mp4") || name.startsWith("noopmp4")) return "video/mp4";
        return "text/plain";
    }

    private String readAsset(String path) throws IOException {
        try (InputStream in = ctx.getAssets().open(path)) {
            return new String(readAll(in), "UTF-8");
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }
}
