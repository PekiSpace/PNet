package cz.peki.web;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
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
 * Blokování reklam: seznamy filtrů (stahují se a aktualizují samy, nebo ze souboru),
 * jádro {@link FilterEngine} a kód vkládaný do stránek (skrývání prvků a skriptlety uBO).
 */
final class Filters {
    static final class Sub {
        String id;
        String name;
        String url;        // null = ze souboru
        boolean enabled;
        boolean trusted;   // seznamy uBO smí používat trusted-* skriptlety
        long updated;
        int rules;
        String error;
    }

    private static final String UBO = "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/";

    /** Výchozí odběry: id, název, adresa, důvěryhodný. */
    private static final String[][] DEFAULTS = {
            {"ubo-filters", "uBlock filters", UBO + "filters.txt", "1"},
            {"ubo-badware", "uBlock – nebezpečné weby", UBO + "badware.txt", "1"},
            {"ubo-privacy", "uBlock – soukromí", UBO + "privacy.txt", "1"},
            {"ubo-unbreak", "uBlock – opravy webů", UBO + "unbreak.txt", "1"},
            {"ubo-quick", "uBlock – rychlé opravy", UBO + "quick-fixes.txt", "1"},
            {"easylist", "EasyList", "https://easylist.to/easylist/easylist.txt", "0"},
            {"easyprivacy", "EasyPrivacy (sledování)", "https://easylist.to/easylist/easyprivacy.txt", "0"},
            {"czsk", "EasyList Czech and Slovak", "https://raw.githubusercontent.com/tomasko126/easylistczechandslovak/master/filters.txt", "0"},
            {"ubo-cookies", "uBlock – cookie lišty", UBO + "annoyances-cookies.txt", "1"},
            {"easylist-cookies", "EasyList – cookie lišty", "https://ublockorigin.github.io/uAssets/thirdparties/easylist-cookies.txt", "0"},
    };
    private static final int DEFAULTS_VERSION = 3;
    private static final long UPDATE_EVERY = 4L * 24 * 60 * 60 * 1000;

    private static Filters instance;

    static synchronized Filters get(Context c) {
        if (instance == null) instance = new Filters(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final File dir;
    private final Scriptlets scriptlets;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Sub> lists = new ArrayList<>();
    private final Set<String> siteOff = new HashSet<>();
    private volatile String[] siteOffSnapshot = new String[0];
    private volatile FilterEngine engine = new FilterEngine();
    private volatile String docScript;
    private volatile int version;
    private volatile boolean enabled;
    private volatile boolean busy;
    private Runnable onChanged;

    private Filters(Context c) {
        ctx = c;
        prefs = c.getSharedPreferences("filters", Context.MODE_PRIVATE);
        dir = new File(c.getFilesDir(), "filters");
        dir.mkdirs();
        scriptlets = Scriptlets.get(c);
        enabled = prefs.getBoolean("enabled", true);
        siteOff.addAll(prefs.getStringSet("site_off", new HashSet<>()));
        siteOffSnapshot = siteOff.toArray(new String[0]);
        engine.finish();
        load();
        worker.execute(this::rebuild);
    }

    /** Zavolá se na hlavním vlákně, když se změní pravidla (kvůli novému skriptu v panelech). */
    void setOnChanged(Runnable r) {
        onChanged = r;
    }

    int version() {
        return version;
    }

    // ------------------------------------------------------------------ síť (volá se mimo hlavní vlákno)

    FilterEngine.Verdict match(String url, String host, String pageHost, int type, String method) {
        if (!enabled || host == null) return FilterEngine.ALLOW;
        if (pageHost != null && isOff(pageHost)) return FilterEngine.ALLOW;
        return engine.match(url, host, pageHost, type, method);
    }

    byte[] redirect(String name) {
        return scriptlets.redirect(name);
    }

    private boolean isOff(String host) {
        return FilterEngine.anyHostMatch(siteOffSnapshot, host);
    }

    // ------------------------------------------------------------------ stránka: skrývání a skriptlety

    /**
     * Skript na začátek každého dokumentu: knihovna skriptletů z uBO, obecná skrývací pravidla
     * a synchronní dotaz do aplikace (PekiCos) na pravidla pro konkrétní web.
     */
    String documentStartScript() {
        return docScript;
    }

    /** Objekt pro addJavascriptInterface – stránka si řekne o pravidla pro svůj web. */
    final Object bridge = new Object() {
        /** {"off":true} nebo {"g":bool, "u":[odkryté obecné], "h":[selektory], "s":[sel,styl,…], "j":[[skriptlet,args…]…]} */
        @JavascriptInterface
        public String rules(String host) {
            try {
                JSONObject o = new JSONObject();
                if (!enabled || host == null || host.isEmpty() || isOff(host)) {
                    o.put("off", true);
                    return o.toString();
                }
                FilterEngine e = engine;
                List<String>[] cos = e.cosmeticForSpecific(host);
                o.put("g", !e.specialFor(host, FilterEngine.GENERICHIDE) && !e.specialFor(host, FilterEngine.ELEMHIDE));
                o.put("h", new JSONArray(cos[0]));
                o.put("s", new JSONArray(cos[1]));
                o.put("u", new JSONArray(cos[2]));
                o.put("p", new JSONArray(cos[3]));
                JSONArray js = new JSONArray();
                for (String call : e.scriptletsFor(host)) {
                    JSONArray a = new JSONArray(call);
                    String name = scriptlets.canonical(a.optString(0));
                    if (name == null) continue;
                    a.put(0, name);
                    js.put(a);
                }
                o.put("j", js);
                return o.toString();
            } catch (Exception ex) {
                return "{\"off\":true}";
            }
        }
    };

    private String buildDocScript(FilterEngine e) {
        StringBuilder b = new StringBuilder();
        b.append("(function(){var __b=window.PekiCos;if(!__b)return;var __h=location.hostname;if(!__h)return;var __r;")
                .append("try{__r=JSON.parse(__b.rules(__h));}catch(x){return;}if(__r.off)return;\n");
        // skriptlety uBO – musí běžet dřív než skripty stránky
        b.append("if(__r.j.length){(function(){\n").append(scriptlets.library(e.usedScriptlets))
                .append("for(var i=0;i<__r.j.length;i++){var c=__r.j[i],f=__F[c[0]];if(f){try{f.apply(null,c.slice(1));}catch(x){}}}\n")
                .append("})();}\n");
        // obecná skrývací pravidla rozdělená podle třídy/id – vkládají se, jen když se taková třída/id na stránce objeví
        JSONObject byClass = new JSONObject(), byId = new JSONObject();
        JSONArray always = new JSONArray();
        java.util.regex.Pattern simple = java.util.regex.Pattern.compile("^([.#])([A-Za-z0-9_-]+)(?![\\\\A-Za-z0-9_-])");
        try {
            for (String sel : e.genericSelectors()) {
                java.util.regex.Matcher m = simple.matcher(sel);
                if (sel.indexOf(',') < 0 && m.find()) {
                    JSONObject map = m.group(1).equals(".") ? byClass : byId;
                    JSONArray l = map.optJSONArray(m.group(2));
                    if (l == null) map.put(m.group(2), l = new JSONArray());
                    l.put(sel);
                } else {
                    always.put(sel);
                }
            }
        } catch (org.json.JSONException ignored) {
        }
        b.append("var __G={c:").append(byClass).append(",i:").append(byId).append(",h:").append(always).append("};\n");
        b.append(COSMETIC_JS);
        b.append("})();");
        return b.toString();
    }

    /**
     * Skrývání ve stránce: vlastní styl (stránka ho nevidí v DOM), obecná pravidla jen pro třídy/id,
     * které na stránce jsou (jako uBO), a procedurální pravidla (:has-text, :upward, :remove-attr …).
     */
    private static final String COSMETIC_JS = String.join("\n",
            "try{",
            "var sh=new CSSStyleSheet(),un=new Set(__r.u),adopted=false;",
            "function adopt(){if(!adopted&&sh.cssRules.length){adopted=true;document.adoptedStyleSheets=document.adoptedStyleSheets.concat([sh]);}}",
            "function ins(r){try{sh.insertRule(r,sh.cssRules.length);return true;}catch(x){return false;}}",
            "function hide(l){var q=[];for(var i=0;i<l.length;i++)if(!un.has(l[i]))q.push(l[i]);",
            " for(var i=0;i<q.length;i+=40){var c=q.slice(i,i+40);if(!ins(c.join(',')+'{display:none!important}'))for(var k=0;k<c.length;k++)ins(c[k]+'{display:none!important}');}adopt();}",
            "hide(__r.h);",
            "for(var i=0;i+1<__r.s.length;i+=2)ins(__r.s[i]+'{'+__r.s[i+1]+'}');adopt();",
            "var gen=__r.g,seenC=new Set(),seenI=new Set(),pend=[];",
            "if(gen)hide(__G.h);",
            "function el(e){if(!gen)return;var id=e.id;if(id&&typeof id==='string'&&!seenI.has(id)){seenI.add(id);var l=__G.i[id];if(l)pend.push.apply(pend,l);}",
            " var cl=e.classList;if(cl)for(var k=0;k<cl.length;k++){var c=cl[k];if(!seenC.has(c)){seenC.add(c);var l2=__G.c[c];if(l2)pend.push.apply(pend,l2);}}}",
            "function tree(r){if(!r||r.nodeType!==1)return;el(r);var a=r.querySelectorAll('[id],[class]');for(var k=0;k<a.length;k++)el(a[k]);}",
            "function flush(){if(pend.length){var p=pend;pend=[];hide(p);}}",
            // procedurální pravidla
            "function re(a){var m=/^\\/(.*)\\/([a-z]*)$/.exec(a);return m?new RegExp(m[1],m[2]):null;}",
            "function txt(a){var r=re(a);return r?function(s){return r.test(s);}:function(s){return s.indexOf(a)>=0;};}",
            "var OPS=['has-text','-abp-contains','contains','upward','nth-ancestor','matches-css-before','matches-css-after','matches-css','min-text-length','matches-path','remove-attr','remove-class','remove','style'];",
            "function parse(s){var steps=[],cur='',i=0,d=0,q='';",
            " while(i<s.length){var ch=s[i];",
            "  if(q){cur+=ch;if(ch==='\\\\'){cur+=s[i+1]||'';i+=2;continue;}if(ch===q)q='';i++;continue;}",
            "  if(ch==='\"'||ch===\"'\"){q=ch;cur+=ch;i++;continue;}",
            "  if(ch==='('||ch==='['){d++;cur+=ch;i++;continue;}if(ch===')'||ch===']'){d--;cur+=ch;i++;continue;}",
            "  if(d===0&&ch===':'){var op=null;for(var k=0;k<OPS.length;k++)if(s.substr(i+1,OPS[k].length+1)===OPS[k]+'('){op=OPS[k];break;}",
            "   if(op){var j=i+op.length+2,dd=1,st=j;while(j<s.length&&dd>0){if(s[j]==='(')dd++;else if(s[j]===')')dd--;j++;}",
            "    if(dd!==0)return null;steps.push({c:cur});cur='';steps.push({o:op,a:s.slice(st,j-1)});i=j;continue;}}",
            "  cur+=ch;i++;}",
            " steps.push({c:cur});var out=[];for(var k=0;k<steps.length;k++){var t=steps[k];if(t.c!==undefined){if(t.c.trim()||k===0)out.push(t);}else out.push(t);}",
            " return out;}",
            "function run(rule){var nodes,act=null;",
            " for(var k=0;k<rule.length;k++){var t=rule[k];",
            "  if(t.c!==undefined){var c=t.c;if(k===0){nodes=c.trim()?Array.prototype.slice.call(document.querySelectorAll(c)):[document.documentElement];continue;}",
            "   var cc=c.trim();var rel=/^\\s/.test(c)||cc[0]==='>';var n2=[];",
            "   nodes.forEach(function(n){if(rel){try{n.querySelectorAll(':scope '+cc).forEach(function(x){n2.push(x);});}catch(x){}}else if(n.matches(cc))n2.push(n);});nodes=n2;continue;}",
            "  var a=t.a;switch(t.o){",
            "   case 'has-text':case '-abp-contains':case 'contains':var f=txt(a);nodes=nodes.filter(function(n){return f(n.textContent||'');});break;",
            "   case 'upward':case 'nth-ancestor':var num=/^\\d+$/.test(a)?+a:0;nodes=nodes.map(function(n){if(num){var p=n;for(var u=0;u<num&&p;u++)p=p.parentElement;return p;}return n.parentElement?n.parentElement.closest(a):null;}).filter(Boolean);break;",
            "   case 'matches-css':case 'matches-css-before':case 'matches-css-after':var ci=a.indexOf(':'),pr=a.slice(0,ci).trim(),vf=txt(a.slice(ci+1).trim());",
            "    var pse=t.o==='matches-css-before'?'::before':t.o==='matches-css-after'?'::after':null;nodes=nodes.filter(function(n){return vf(getComputedStyle(n,pse).getPropertyValue(pr));});break;",
            "   case 'min-text-length':nodes=nodes.filter(function(n){return (n.textContent||'').length>=+a;});break;",
            "   case 'matches-path':if(!txt(a)(location.pathname+location.search))nodes=[];break;",
            "   default:act=t;}",
            " }",
            " nodes.forEach(function(n){if(!n)return;if(!act){n.style.setProperty('display','none','important');return;}",
            "  if(act.o==='remove')n.remove();else if(act.o==='style')n.setAttribute('style',(n.getAttribute('style')||'')+';'+act.a);",
            "  else if(act.o==='remove-attr'){var ar=re(act.a);for(var z=n.attributes.length-1;z>=0;z--){var an=n.attributes[z].name;if(ar?ar.test(an):act.a.split('|').indexOf(an)>=0)n.removeAttribute(an);}}",
            "  else if(act.o==='remove-class'){var cr=re(act.a);Array.prototype.slice.call(n.classList).forEach(function(c){if(cr?cr.test(c):act.a.split('|').indexOf(c)>=0)n.classList.remove(c);});}});}",
            "var P=[];for(var i=0;i<__r.p.length;i++){var pp=parse(__r.p[i]);if(pp)P.push(pp);}",
            "var tm=0;function proc(){tm=0;for(var k=0;k<P.length;k++){try{run(P[k]);}catch(x){}}}",
            "function later(){if(P.length&&!tm)tm=setTimeout(proc,120);}",
            // sledování změn stránky
            "new MutationObserver(function(ms){for(var i=0;i<ms.length;i++){var m=ms[i];",
            " if(m.type==='attributes')el(m.target);else for(var k=0;k<m.addedNodes.length;k++)tree(m.addedNodes[k]);}flush();later();})",
            " .observe(document,{childList:true,subtree:true,attributes:gen,attributeFilter:gen?['class','id']:undefined});",
            "tree(document.documentElement);flush();",
            "document.addEventListener('DOMContentLoaded',function(){tree(document.documentElement);flush();proc();});",
            "}catch(x){}");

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
        siteOffSnapshot = siteOff.toArray(new String[0]);
        prefs.edit().putStringSet("site_off", new HashSet<>(siteOff)).apply();
    }

    synchronized List<Sub> lists() {
        return new ArrayList<>(lists);
    }

    int ruleCount() {
        return engine.size();
    }

    boolean isBusy() {
        return busy;
    }

    synchronized void setListEnabled(String id, boolean on) {
        Sub l = find(id);
        if (l == null) return;
        l.enabled = on;
        save();
        worker.execute(() -> {
            if (on && l.url != null && l.updated == 0) download(l);
            rebuild();
        });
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

    void addUrl(String url, Runnable done) {
        Sub l = new Sub();
        l.id = UUID.randomUUID().toString();
        l.url = url.trim();
        l.name = Uri.parse(l.url).getLastPathSegment();
        if (l.name == null) l.name = l.url;
        l.enabled = true;
        l.trusted = l.url.startsWith(UBO);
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

    void addFile(Uri uri, String name, Runnable done) {
        worker.execute(() -> {
            busy = true;
            Sub l = new Sub();
            l.id = UUID.randomUUID().toString();
            l.name = name != null ? name : "Vlastní filtr";
            l.enabled = true;
            try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("nelze otevřít");
                writeFile(new File(dir, l.id + ".txt"), readAll(in));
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

    void updateIfOld() {
        if (!enabled) return;
        long now = System.currentTimeMillis();
        boolean old = false;
        synchronized (this) {
            for (Sub l : lists) if (l.enabled && l.url != null && now - l.updated > UPDATE_EVERY) old = true;
        }
        if (old) updateAll(false, null);
        else downloadMissing();
    }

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
        try {
            String text = fetchWithIncludes(l.url, 0);
            File tmp = new File(dir, l.id + ".tmp");
            writeFile(tmp, text.getBytes(StandardCharsets.UTF_8));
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
        }
    }

    /** Stáhne seznam a vloží do něj soubory z „!#include soubor.txt“ (jen ze stejné složky). */
    private String fetchWithIncludes(String url, int depth) throws IOException {
        String text = new String(httpGet(url), StandardCharsets.UTF_8);
        if (depth > 2 || !text.contains("!#include ")) return text;
        StringBuilder out = new StringBuilder(text.length() * 2);
        String base = url.substring(0, url.lastIndexOf('/') + 1);
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.startsWith("!#include ")) {
                String rel = t.substring(10).trim();
                if (!rel.contains("://") && !rel.contains("..")) {
                    try {
                        out.append(fetchWithIncludes(base + rel, depth + 1)).append('\n');
                    } catch (IOException ignored) {
                    }
                }
                continue;
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    /** Znovu sestaví jádro ze všech zapnutých seznamů. */
    private void rebuild() {
        FilterEngine e = new FilterEngine();
        // vestavěné opravy PBrowseru (assets/pekiweb-filters.txt) – vždy zapnuté
        try (InputStreamReader in = new InputStreamReader(ctx.getAssets().open("pekiweb-filters.txt"), StandardCharsets.UTF_8)) {
            e.add(in, true);
        } catch (IOException ignored) {
        }
        for (Sub l : lists()) {
            if (!l.enabled) continue;
            File f = new File(dir, l.id + ".txt");
            if (!f.exists()) continue;
            int n;
            try (InputStreamReader in = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) {
                n = e.add(in, l.trusted);
            } catch (IOException ex) {
                n = 0;
            }
            synchronized (this) {
                l.rules = n;
            }
        }
        e.finish();
        String script = buildDocScript(e);
        synchronized (this) {
            save();
        }
        engine = e;
        docScript = script;
        version++;
        main.post(() -> {
            if (onChanged != null) onChanged.run();
        });
    }

    // ------------------------------------------------------------------ uložení seznamů

    private Sub find(String id) {
        for (Sub l : lists) if (l.id.equals(id)) return l;
        return null;
    }

    private void load() {
        String json = prefs.getString("lists", null);
        if (json != null) {
            try {
                JSONArray a = new JSONArray(json);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    Sub l = new Sub();
                    l.id = o.getString("id");
                    l.name = o.optString("name", "");
                    l.url = o.isNull("url") ? null : o.optString("url", null);
                    l.enabled = o.optBoolean("enabled", true);
                    l.trusted = o.optBoolean("trusted", l.url != null && l.url.startsWith(UBO));
                    l.updated = o.optLong("updated", 0);
                    l.rules = o.optInt("rules", 0);
                    l.error = o.isNull("error") ? null : o.optString("error", null);
                    lists.add(l);
                }
            } catch (JSONException ignored) {
            }
        }
        // doplnit výchozí seznamy, které ještě nemáme (i po aktualizaci aplikace)
        if (prefs.getInt("defaults", 0) < DEFAULTS_VERSION) {
            int pos = 0;
            for (String[] d : DEFAULTS) {
                if (find(d[0]) != null) continue;
                Sub l = new Sub();
                l.id = d[0];
                l.name = d[1];
                l.url = d[2];
                l.trusted = d[3].equals("1");
                l.enabled = true;
                lists.add(Math.min(pos++, lists.size()), l);
            }
            prefs.edit().putInt("defaults", DEFAULTS_VERSION).apply();
            save();
        }
    }

    /** Seznamy, které ještě nikdy nebyly stažené (třeba nově přidané výchozí) – stáhnout hned. */
    void downloadMissing() {
        boolean missing = false;
        synchronized (this) {
            for (Sub l : lists) if (l.enabled && l.url != null && l.updated == 0) missing = true;
        }
        if (!missing || !enabled) return;
        worker.execute(() -> {
            busy = true;
            for (Sub l : lists()) if (l.enabled && l.url != null && l.updated == 0) download(l);
            rebuild();
            busy = false;
        });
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
                o.put("trusted", l.trusted);
                o.put("updated", l.updated);
                o.put("rules", l.rules);
                o.put("error", l.error == null ? JSONObject.NULL : l.error);
                a.put(o);
            }
        } catch (JSONException ignored) {
        }
        prefs.edit().putString("lists", a.toString()).apply();
    }

    private static byte[] httpGet(String url) throws IOException {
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

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private static void writeFile(File f, byte[] data) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }
}
