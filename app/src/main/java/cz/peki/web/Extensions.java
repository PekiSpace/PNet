package cz.peki.web;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Uživatelské skripty a styly: instalace z odkazu nebo souboru, samočinné aktualizace,
 * a sestavení kódu, který se vloží do stránky.
 */
final class Extensions {
    interface Result<T> {
        void done(T value, String error);
    }

    private static final long UPDATE_EVERY = 24L * 60 * 60 * 1000;

    private static Extensions instance;

    static synchronized Extensions get(Context c) {
        if (instance == null) instance = new Extensions(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final File dir;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile List<UserExt> list = new ArrayList<>();
    private volatile boolean busy;

    private Extensions(Context c) {
        ctx = c;
        prefs = c.getSharedPreferences("extensions", Context.MODE_PRIVATE);
        dir = new File(c.getFilesDir(), "ext");
        dir.mkdirs();
        load();
    }

    List<UserExt> all() {
        return new ArrayList<>(list);
    }

    boolean isBusy() {
        return busy;
    }

    // ------------------------------------------------------------------ vkládání do stránky

    /** Mění se při každé změně skriptů/stylů – podle toho se znovu registruje skript v panelech. */
    int version() {
        return version;
    }

    private volatile int version;
    /** Tajný klíč pro GM_xmlhttpRequest: zná ho jen náš vložený kód, stránka si ho nepřečte. */
    private final String token = randomToken();

    private void changed() {
        version++;
    }

    /**
     * Jeden skript pro {@code WebViewCompat.addDocumentStartJavaScript}: spustí se na začátku každého
     * dokumentu a sám rozhodne, které styly a skripty na adresu patří a kdy je spustit (@run-at).
     */
    String documentStartScript() {
        StringBuilder body = new StringBuilder();
        for (UserExt e : list) {
            if (!e.enabled || e.error != null) continue;
            if (UserExt.CSS.equals(e.type)) {
                for (UserExt.Section sec : e.sections) {
                    body.append("if(").append(sectionCondJs(sec)).append("){")
                            .append(styleJs(e, sec.css)).append("}\n");
                }
            } else if (e.code != null) {
                body.append("if(").append(matchJs(e)).append("){__when(").append(JSONObject.quote(e.runAt))
                        .append(",function(){").append(scriptJs(e)).append("});}\n");
            }
        }
        if (body.length() == 0) return null;
        return "(function(){if(window.top!==window)return;var __u=location.href,__h=location.hostname;"
                + "if(!/^https?:/.test(__u))return;\n" + prelude(true) + body + "})();";
    }

    /**
     * Náhradní cesta pro starší WebView bez document-start skriptů: JavaScript k vložení po zobrazení
     * stránky ({@code early}) nebo po jejím načtení.
     */
    String scriptsFor(String url, boolean early) {
        StringBuilder out = new StringBuilder();
        for (UserExt e : list) {
            if (!e.enabled || e.error != null) continue;
            if (UserExt.CSS.equals(e.type)) {
                String css = e.cssFor(url);
                if (!css.isEmpty()) out.append(styleJs(e, css));
            } else if (e.code != null && e.matches(url)) {
                boolean idle = "document-idle".equals(e.runAt);
                if (early == idle) continue;
                out.append(scriptJs(e));
            }
        }
        if (out.length() == 0) return null;
        return "(function(){\n" + prelude(false) + out + "})();";
    }

    /** Společní pomocníci: přidání prvku, spuštění v pravou chvíli, GM_xmlhttpRequest. */
    private String prelude(boolean nativeXhr) {
        return "if(!window.__peki)Object.defineProperty(window,'__peki',{value:{},enumerable:false});\n"
                + "function __add(el){var p=document.head||document.documentElement;if(p){p.appendChild(el);return;}"
                + "new MutationObserver(function(m,o){var q=document.head||document.documentElement;if(q){o.disconnect();q.appendChild(el);}})"
                + ".observe(document,{childList:true,subtree:true});}\n"
                + "function __when(at,f){if(at==='document-start')f();else if(at==='document-idle'){if(document.readyState==='complete')f();"
                + "else window.addEventListener('load',f);}else{if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',f);else f();}}\n"
                + "var __gm=" + (nativeXhr ? "window.PekiGM" : "null") + ",__post=__gm&&__gm.postMessage?__gm.postMessage.bind(__gm):null,"
                + "__json=JSON.stringify,__parse=JSON.parse,__cb={},__n=0;\n"
                + "if(__post){__gm.addEventListener('message',function(ev){try{var r=__parse(ev.data);var f=__cb[r.id];if(f){delete __cb[r.id];f(r);}}catch(x){}});}\n"
                + "function __xhr(d){var id=++__n;"
                + "function ok(r){var o={status:r.status,statusText:r.statusText||'',responseText:r.body,response:r.body,finalUrl:r.url,readyState:4,"
                + "responseHeaders:r.headers||''};if(d.responseType==='json'){try{o.response=__parse(r.body);}catch(x){}}"
                + "d.onload&&d.onload(o);d.onloadend&&d.onloadend(o);}\n"
                + "function bad(m){var o={error:m,status:0,readyState:4};d.onerror&&d.onerror(o);d.onloadend&&d.onloadend(o);}\n"
                + "var url;try{url=new URL(d.url,location.href).href;}catch(x){bad('bad url');return {abort:function(){}};}\n"
                + "if(__post){__cb[id]=function(r){if(r.error)bad(r.error);else ok(r);};"
                + "__post(__json({t:" + JSONObject.quote(token) + ",id:id,method:d.method||'GET',url:url,headers:d.headers||{},"
                + "data:d.data==null?null:String(d.data),anonymous:!!d.anonymous}));return {abort:function(){delete __cb[id];}};}\n"
                + "fetch(url,{method:d.method||'GET',headers:d.headers||{},body:d.data,credentials:d.anonymous?'omit':'include'})"
                + ".then(function(r){return r.text().then(function(t){ok({status:r.status,statusText:r.statusText,body:t,url:r.url});});})"
                + ".catch(function(x){bad(String(x));});return {abort:function(){}};}\n";
    }

    private static String styleJs(UserExt e, String css) {
        return "(function(){var id='peki-style-" + e.id + "';var s=document.getElementById(id);"
                + "if(!s){s=document.createElement('style');s.id=id;__add(s);}"
                + "s.textContent=" + JSONObject.quote(css) + ";})();\n";
    }

    private static String scriptJs(UserExt e) {
        String id = JSONObject.quote(e.id);
        String name = JSONObject.quote(e.name);
        return "(function(){if(window.__peki[" + id + "])return;window.__peki[" + id + "]=1;\n"
                + "var GM_info={script:{name:" + name + ",version:" + JSONObject.quote(e.version) + "},scriptHandler:'PBrowser',version:'1'};\n"
                + "var __P='__peki_'+" + id + "+'_';\n"
                + "function GM_getValue(k,d){try{var v=localStorage.getItem(__P+k);return v===null?d:JSON.parse(v);}catch(x){return d;}}\n"
                + "function GM_setValue(k,v){try{localStorage.setItem(__P+k,JSON.stringify(v));}catch(x){}}\n"
                + "function GM_deleteValue(k){try{localStorage.removeItem(__P+k);}catch(x){}}\n"
                + "function GM_listValues(){var o=[];try{for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);if(k.indexOf(__P)==0)o.push(k.substring(__P.length));}}catch(x){}return o;}\n"
                + "function GM_addStyle(c){var s=document.createElement('style');s.textContent=c;__add(s);return s;}\n"
                + "function GM_addElement(a,b,c){var p=typeof a==='string'?null:a,t=p?b:a,at=p?c:b;var el=document.createElement(t);"
                + "for(var k in (at||{}))if(k==='textContent')el.textContent=at[k];else el.setAttribute(k,at[k]);if(p)p.appendChild(el);else __add(el);return el;}\n"
                + "function GM_openInTab(u){window.open(u,'_blank');}\n"
                + "function GM_setClipboard(t){try{navigator.clipboard.writeText(t);}catch(x){}}\n"
                + "function GM_log(){console.log.apply(console,arguments);}\n"
                + "function GM_registerMenuCommand(){return 0;}function GM_unregisterMenuCommand(){}\n"
                + "var GM_xmlhttpRequest=__xhr;\n"
                + "var GM={info:GM_info,getValue:function(k,d){return Promise.resolve(GM_getValue(k,d));},setValue:function(k,v){GM_setValue(k,v);return Promise.resolve();},"
                + "deleteValue:function(k){GM_deleteValue(k);return Promise.resolve();},listValues:function(){return Promise.resolve(GM_listValues());},"
                + "addStyle:function(c){return Promise.resolve(GM_addStyle(c));},addElement:GM_addElement,openInTab:GM_openInTab,setClipboard:GM_setClipboard,"
                + "xmlHttpRequest:__xhr,registerMenuCommand:GM_registerMenuCommand};\n"
                + "var unsafeWindow=window;\n"
                + "try{\n" + (e.req != null ? e.req + "\n" : "") + e.code + "\n}catch(x){console.error('['+" + name + "+']',x);}\n"
                + "})();\n";
    }

    /** Podmínka @match/@include/@exclude jako JavaScript nad proměnnou __u. */
    private static String matchJs(UserExt e) {
        StringBuilder b = new StringBuilder("(");
        if (e.includeJs.isEmpty()) b.append("true");
        for (int i = 0; i < e.includeJs.size(); i++) {
            if (i > 0) b.append("||");
            b.append("new RegExp(").append(JSONObject.quote(e.includeJs.get(i))).append(",'i').test(__u)");
        }
        b.append(")");
        for (String x : e.excludeJs) b.append("&&!new RegExp(").append(JSONObject.quote(x)).append(",'i').test(__u)");
        return b.toString();
    }

    /** Podmínka sekce stylu (@-moz-document) jako JavaScript nad __u a __h. */
    private static String sectionCondJs(UserExt.Section s) {
        if (s.conds.isEmpty()) return "true";
        StringBuilder b = new StringBuilder();
        for (String[] c : s.conds) {
            if (b.length() > 0) b.append("||");
            String v = JSONObject.quote(c[1]);
            switch (c[0]) {
                case "domain":
                    b.append("(__h===").append(v).append("||__h.endsWith('.'+").append(v).append("))");
                    break;
                case "url":
                    b.append("__u===").append(v);
                    break;
                case "url-prefix":
                    b.append("__u.indexOf(").append(v).append(")===0");
                    break;
                default:
                    b.append("(function(){try{return new RegExp('^(?:'+").append(v).append("+')$').test(__u);}catch(x){return false;}})()");
            }
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ GM_xmlhttpRequest přes aplikaci (bez omezení CORS)

    /** Zpráva ze stránky → HTTP požadavek → odpověď zpět. {@code reply} se volá na hlavním vlákně. */
    void gmRequest(String message, java.util.function.Consumer<String> reply) {
        JSONObject in;
        try {
            in = new JSONObject(message);
        } catch (JSONException ex) {
            return;
        }
        if (!token.equals(in.optString("t"))) return;   // nepřišlo od našeho skriptu
        int id = in.optInt("id");
        gmPool.execute(() -> {
            JSONObject out = new JSONObject();
            HttpURLConnection c = null;
            try {
                out.put("id", id);
                String url = in.getString("url");
                if (!url.startsWith("http://") && !url.startsWith("https://")) throw new IOException("jen http/https");
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(true);
                c.setRequestMethod(in.optString("method", "GET").toUpperCase(java.util.Locale.ROOT));
                JSONObject h = in.optJSONObject("headers");
                if (h != null) {
                    java.util.Iterator<String> it = h.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        c.setRequestProperty(k, h.optString(k));
                    }
                }
                if (!in.optBoolean("anonymous")) {
                    String cookie = android.webkit.CookieManager.getInstance().getCookie(url);
                    if (cookie != null && c.getRequestProperty("Cookie") == null) c.setRequestProperty("Cookie", cookie);
                }
                String data = in.isNull("data") ? null : in.optString("data", null);
                if (data != null) {
                    c.setDoOutput(true);
                    try (OutputStream os = c.getOutputStream()) {
                        os.write(data.getBytes(StandardCharsets.UTF_8));
                    }
                }
                int code = c.getResponseCode();
                InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                String body = is == null ? "" : readAll(is);
                if (is != null) is.close();
                StringBuilder headers = new StringBuilder();
                for (java.util.Map.Entry<String, List<String>> en : c.getHeaderFields().entrySet()) {
                    if (en.getKey() == null) continue;
                    for (String v : en.getValue()) headers.append(en.getKey()).append(": ").append(v).append("\r\n");
                }
                out.put("status", code);
                out.put("statusText", c.getResponseMessage() == null ? "" : c.getResponseMessage());
                out.put("body", body);
                out.put("url", c.getURL().toString());
                out.put("headers", headers.toString());
            } catch (Exception ex) {
                try {
                    out.put("error", String.valueOf(ex.getMessage()));
                } catch (JSONException ignored) {
                }
            } finally {
                if (c != null) c.disconnect();
            }
            String json = out.toString();
            main.post(() -> reply.accept(json));
        });
    }

    private final ExecutorService gmPool = Executors.newFixedThreadPool(3);

    private static String randomToken() {
        byte[] b = new byte[16];
        new java.security.SecureRandom().nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    // ------------------------------------------------------------------ instalace

    /** Stáhne skript/styl z adresy a rozebere ho (k potvrzení instalace). */
    void fetch(String url, String type, Result<Pending> cb) {
        worker.execute(() -> {
            try {
                String code = download(url);
                Pending p = new Pending(prepare(code, type, Uri.parse(url).getLastPathSegment()), code);
                p.ext.source = url;
                main.post(() -> cb.done(p, p.ext.error));
            } catch (IOException e) {
                main.post(() -> cb.done(null, "Stažení selhalo: " + e.getMessage()));
            }
        });
    }

    /** Načte skript/styl ze souboru. */
    void fromFile(Uri uri, String fileName, Result<Pending> cb) {
        worker.execute(() -> {
            try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("nelze otevřít");
                String code = readAll(in);
                String type = fileName != null && fileName.toLowerCase().endsWith(".css") ? UserExt.CSS
                        : code.contains("==UserScript==") ? UserExt.JS
                        : code.contains("==UserStyle==") || code.contains("@-moz-document") ? UserExt.CSS : UserExt.JS;
                Pending p = new Pending(prepare(code, type, fileName), code);
                main.post(() -> cb.done(p, p.ext.error));
            } catch (IOException e) {
                main.post(() -> cb.done(null, "Soubor nejde načíst"));
            }
        });
    }

    /** Rozebraný, ještě nenainstalovaný skript nebo styl. */
    static final class Pending {
        final UserExt ext;
        final String code;

        Pending(UserExt ext, String code) {
            this.ext = ext;
            this.code = code;
        }
    }

    private static UserExt prepare(String code, String type, String fallbackName) {
        if (fallbackName != null) fallbackName = fallbackName.replaceAll("\\.user\\.(js|css)$|\\.(js|css)$", "");
        return UserExt.CSS.equals(type) ? UserExt.parseCss(code, fallbackName) : UserExt.parseJs(code);
    }

    /** Nainstaluje (nebo nahradí stejnojmenný z téže adresy) a stáhne @require knihovny. */
    void install(Pending p, Result<UserExt> cb) {
        worker.execute(() -> {
            UserExt e = p.ext;
            UserExt old = findSame(e);
            e.id = old != null ? old.id : UUID.randomUUID().toString().substring(0, 8);
            e.enabled = old == null || old.enabled;
            String err = store(e, p.code);
            if (err != null) {
                main.post(() -> cb.done(null, err));
                return;
            }
            List<UserExt> l = new ArrayList<>(list);
            if (old != null) l.set(l.indexOf(old), e);
            else l.add(e);
            list = l;
            save();
            changed();
            main.post(() -> cb.done(e, null));
        });
    }

    private String store(UserExt e, String code) {
        try {
            if (UserExt.JS.equals(e.type)) {
                StringBuilder req = new StringBuilder();
                for (String r : e.requires) req.append(download(r)).append("\n;\n");
                e.req = req.length() > 0 ? req.toString() : null;
                write(e.id + ".req.js", e.req);
                write(e.id + ".js", code);
                e.code = code;
            } else {
                write(e.id + ".css", code);
            }
            e.updated = System.currentTimeMillis();
            return null;
        } catch (IOException ex) {
            return "Nepovedlo se stáhnout knihovnu (@require): " + ex.getMessage();
        }
    }

    private UserExt findSame(UserExt e) {
        for (UserExt o : list) {
            if (!o.type.equals(e.type)) continue;
            boolean sameSource = e.source != null && e.source.equals(o.source);
            if (sameSource || o.name.equals(e.name)) return o;
        }
        return null;
    }

    void setEnabled(UserExt e, boolean on) {
        e.enabled = on;
        save();
        changed();
    }

    void remove(UserExt e) {
        List<UserExt> l = new ArrayList<>(list);
        l.remove(e);
        list = l;
        new File(dir, e.id + ".js").delete();
        new File(dir, e.id + ".req.js").delete();
        new File(dir, e.id + ".css").delete();
        save();
        changed();
    }

    // ------------------------------------------------------------------ aktualizace

    void updateIfOld() {
        if (System.currentTimeMillis() - prefs.getLong("checked", 0) > UPDATE_EVERY) updateAll(null);
    }

    /** Projde skripty a styly s adresou a nainstaluje novější verze. Vrátí počet aktualizovaných. */
    void updateAll(Result<Integer> cb) {
        worker.execute(() -> {
            busy = true;
            int n = 0;
            for (UserExt e : all()) {
                String check = e.updateUrl != null ? e.updateUrl : e.downloadUrl != null ? e.downloadUrl : e.source;
                if (check == null) continue;
                try {
                    String text = download(check);
                    UserExt meta = prepare(text, e.type, e.name);
                    if (meta.error != null || UserExt.compareVersions(meta.version, e.version) <= 0) continue;
                    // .meta.js obsahuje jen hlavičku – celý kód je na downloadURL
                    String full = text;
                    boolean metaOnly = false;
                    if (UserExt.JS.equals(e.type)) {
                        int end = text.indexOf("==/UserScript==");
                        int nl = end < 0 ? -1 : text.indexOf('\n', end);
                        metaOnly = nl < 0 || text.substring(nl + 1).trim().isEmpty();
                    }
                    if (metaOnly) {
                        String dl = meta.downloadUrl != null ? meta.downloadUrl : e.downloadUrl != null ? e.downloadUrl : e.source;
                        if (dl == null) continue;
                        full = download(dl);
                        meta = prepare(full, e.type, e.name);
                        if (meta.error != null) continue;
                    }
                    meta.id = e.id;
                    meta.enabled = e.enabled;
                    meta.source = e.source;
                    if (store(meta, full) != null) continue;
                    List<UserExt> l = new ArrayList<>(list);
                    int i = l.indexOf(e);
                    if (i >= 0) l.set(i, meta);
                    list = l;
                    n++;
                } catch (IOException ignored) {
                }
            }
            save();
            if (n > 0) changed();
            prefs.edit().putLong("checked", System.currentTimeMillis()).apply();
            busy = false;
            int count = n;
            if (cb != null) main.post(() -> cb.done(count, null));
        });
    }

    // ------------------------------------------------------------------ soubory a uložení

    private void load() {
        List<UserExt> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs.getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String id = o.getString("id");
                String type = o.getString("type");
                String code = read(id + (UserExt.CSS.equals(type) ? ".css" : ".js"));
                if (code == null) continue;
                UserExt e = UserExt.CSS.equals(type) ? UserExt.parseCss(code, o.optString("name")) : UserExt.parseJs(code);
                e.id = id;
                e.enabled = o.optBoolean("enabled", true);
                e.source = o.isNull("source") ? null : o.optString("source", null);
                e.updated = o.optLong("updated", 0);
                if (UserExt.JS.equals(type)) {
                    e.code = code;
                    e.req = read(id + ".req.js");
                }
                l.add(e);
            }
        } catch (JSONException ignored) {
        }
        list = l;
    }

    private synchronized void save() {
        JSONArray a = new JSONArray();
        try {
            for (UserExt e : list) {
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("type", e.type);
                o.put("name", e.name);
                o.put("enabled", e.enabled);
                o.put("source", e.source == null ? JSONObject.NULL : e.source);
                o.put("updated", e.updated);
                a.put(o);
            }
        } catch (JSONException ignored) {
        }
        prefs.edit().putString("list", a.toString()).apply();
    }

    private String read(String name) {
        File f = new File(dir, name);
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        } catch (IOException e) {
            return null;
        }
    }

    private void write(String name, String text) throws IOException {
        File f = new File(dir, name);
        if (text == null) {
            f.delete();
            return;
        }
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String download(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                return readAll(in);
            }
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toString("UTF-8");
    }
}
