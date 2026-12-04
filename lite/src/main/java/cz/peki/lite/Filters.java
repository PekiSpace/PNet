package cz.peki.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Filtry ve formátu uBlock Origin / Adblock Plus (EasyList, EasyPrivacy, uBlock filters, EasyList Czech/Slovak).
 * Umí síťová pravidla (||domena^, cesty, *, ^, |, $volby, @@výjimky, /regex/) a schovávání prvků (##, #@#).
 * Procedurální pravidla a skriptlety uBlocku (#?#, ##+js, :has-text …) přeskakuje – ve WebView je nejde spustit.
 * Seznamy se stahují jednou denně (jen ze serverů seznamů, nic se neodesílá).
 */
final class Filters {
    static final String[][] LISTS = {
            {"easylist", "EasyList", "https://easylist.to/easylist/easylist.txt",
                    "https://raw.githubusercontent.com/easylist/easylist/gh-pages/easylist.txt"},
            {"easyprivacy", "EasyPrivacy", "https://easylist.to/easylist/easyprivacy.txt",
                    "https://raw.githubusercontent.com/easylist/easylist/gh-pages/easyprivacy.txt"},
            {"ubo", "uBlock filters", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt",
                    "https://ublockorigin.github.io/uAssets/filters/filters.txt"},
            {"czsk", "EasyList Czech/Slovak", "https://raw.githubusercontent.com/tomasko126/easylistczechandslovak/master/filters.txt",
                    "https://raw.githubusercontent.com/tomasko126/easylistczechandslovak/master/filters.txt"},
    };
    private static final long DAY = 24L * 60 * 60 * 1000;

    private static Filters instance;
    private final Context ctx;
    private volatile Engine engine;
    private volatile boolean busy;
    volatile String status = "";

    static synchronized Filters get(Context c) {
        if (instance == null) instance = new Filters(c.getApplicationContext());
        return instance;
    }

    private Filters(Context c) {
        ctx = c;
    }

    Engine engine() {
        return engine;
    }

    private SharedPreferences prefs() {
        return ctx.getSharedPreferences("filters", Context.MODE_PRIVATE);
    }

    File file(String id) {
        File d = new File(ctx.getFilesDir(), "filters");
        d.mkdirs();
        return new File(d, id + ".txt");
    }

    long updated(String id) {
        return prefs().getLong("checked:" + id, 0);
    }

    int rules(String id) {
        return prefs().getInt("rules:" + id, 0);
    }

    /** Při spuštění: načíst stažené seznamy, a když jsou starší než den, stáhnout nové. */
    void start(Runnable changed) {
        if (busy) return;
        busy = true;
        new Thread(() -> {
            try {
                if (engine == null) build(changed);
                boolean due = false;
                for (String[] l : LISTS) if (!file(l[0]).exists() || System.currentTimeMillis() - updated(l[0]) > DAY) due = true;
                if (due && download(false)) build(changed);
            } finally {
                busy = false;
            }
        }, "filters").start();
    }

    /** Ruční aktualizace z nastavení. */
    void updateNow(Runnable done) {
        if (busy) return;
        busy = true;
        new Thread(() -> {
            try {
                download(true);
                build(null);
            } finally {
                busy = false;
                if (done != null) done.run();
            }
        }, "filters").start();
    }

    boolean busy() {
        return busy;
    }

    /** true = něco nového se stáhlo. */
    private boolean download(boolean force) {
        boolean any = false;
        for (String[] l : LISTS) {
            String id = l[0];
            if (!force && file(id).exists() && System.currentTimeMillis() - updated(id) < DAY) continue;
            status = "Stahuji " + l[1] + "…";
            int r = fetch(id, l[2]);
            if (r < 0 && !l[3].equals(l[2])) r = fetch(id, l[3]);
            if (r >= 0) prefs().edit().putLong("checked:" + id, System.currentTimeMillis()).apply();
            if (r > 0) any = true;
        }
        status = "";
        return any;
    }

    /** 1 = staženo nové, 0 = beze změny (304), -1 = chyba. */
    private int fetch(String id, String url) {
        HttpURLConnection c = null;
        File tmp = new File(file(id).getPath() + ".part");
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setInstanceFollowRedirects(true);
            String etag = prefs().getString("etag:" + id + ":" + url, null);
            if (etag != null && file(id).exists()) c.setRequestProperty("If-None-Match", etag);
            int code = c.getResponseCode();
            if (code == 304) return 0;
            if (code != 200) return -1;
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32768];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                }
                if (total < 1000) return -1;
            }
            if (!tmp.renameTo(file(id))) return -1;
            String e = c.getHeaderField("ETag");
            if (e != null) prefs().edit().putString("etag:" + id + ":" + url, e).apply();
            return 1;
        } catch (Exception e) {
            return -1;
        } finally {
            tmp.delete();
            if (c != null) c.disconnect();
        }
    }

    private void build(Runnable changed) {
        status = "Načítám seznamy…";
        Builder b = new Builder();
        boolean any = false;
        for (String[] l : LISTS) {
            File f = file(l[0]);
            if (!f.exists()) continue;
            any = true;
            int before = b.count;
            try (InputStream in = new FileInputStream(f)) {
                b.read(in);
            } catch (Exception ignored) {
            }
            prefs().edit().putInt("rules:" + l[0], b.count - before).apply();
        }
        status = "";
        if (!any) return;
        Engine e = b.build();
        e.version = engine == null ? 1 : engine.version + 1;
        engine = e;
        if (changed != null) changed.run();
    }

    // =================================================================== síťová pravidla

    static final int T_SCRIPT = 1, T_IMAGE = 2, T_CSS = 4, T_XHR = 8, T_FRAME = 16, T_FONT = 32, T_MEDIA = 64,
            T_OBJECT = 128, T_PING = 256, T_SOCKET = 512, T_OTHER = 1024, T_DOC = 2048;
    static final int T_ALL = 4095 & ~T_DOC;
    /** Typ nejde poznat (Accept: *&#47;*) – může to být skript, fetch, ping … */
    static final int T_UNKNOWN = T_SCRIPT | T_XHR | T_OTHER | T_MEDIA | T_FONT | T_OBJECT;

    static final class Rule {
        String[] segs;          // části mezi * (bez prázdných)
        boolean hostAnchor, startAnchor, endAnchor, leadWild;
        Pattern regex;
        int types = T_ALL;
        byte party;             // 0 = jakékoli, 1 = jen vlastní, 2 = jen cizí
        String[] inc, exc;      // domain=
        boolean important;
        int special;
        String text;            // původní řádek pravidla (pro diagnostiku)            // u výjimek: 1 = celá stránka ($document), 2 = bez obecného skrývání

        boolean matches(String u, int hs, int he, int type, boolean third, String page) {
            if ((types & type) == 0) return false;
            if (party == 1 && third || party == 2 && !third) return false;
            if (inc != null || exc != null) {
                if (page == null) return false;
                if (exc != null && hostIn(page, exc)) return false;
                if (inc != null && !hostIn(page, inc)) return false;
            }
            return matchUrl(u, hs, he);
        }

        boolean matchUrl(String u, int hs, int he) {
            if (regex != null) return regex.matcher(u).find();
            if (segs.length == 0) return true;
            if (hostAnchor) {
                if (leadWild) return m(u, 0, hs, false);
                for (int i = hs; i < he; i++) {
                    if (i == hs || u.charAt(i - 1) == '.') {
                        if (m(u, 0, i, true)) return true;
                    }
                }
                return false;
            }
            if (startAnchor && !leadWild) return m(u, 0, 0, true);
            return m(u, 0, 0, false);
        }

        private boolean m(String u, int si, int pos, boolean anchored) {
            if (si == segs.length) return !endAnchor || pos == u.length();
            String seg = segs[si];
            boolean last = si == segs.length - 1;
            if (anchored) {
                int e = segAt(u, pos, seg);
                if (e < 0) return false;
                if (last) return !endAnchor || e == u.length();
                return m(u, si + 1, e, false);
            }
            char c0 = seg.charAt(0);
            for (int j = pos; j <= u.length(); j++) {
                if (c0 != '^') {
                    int k = u.indexOf(c0, j);
                    if (k < 0) return false;
                    j = k;
                }
                int e = segAt(u, j, seg);
                if (e < 0) continue;
                if (last) {
                    if (!endAnchor || e == u.length()) return true;
                    continue;
                }
                if (m(u, si + 1, e, false)) return true;
            }
            return false;
        }

        private static int segAt(String u, int p, String seg) {
            int len = u.length();
            for (int k = 0; k < seg.length(); k++) {
                char c = seg.charAt(k);
                if (c == '^') {
                    if (p == len) {
                        if (k == seg.length() - 1) return len;
                        return -1;
                    }
                    if (!isSep(u.charAt(p))) return -1;
                    p++;
                } else {
                    if (p >= len || u.charAt(p) != c) return -1;
                    p++;
                }
            }
            return p;
        }
    }

    static boolean isSep(char c) {
        return !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c == '_' || c == '-' || c == '.' || c == '%');
    }

    static boolean hostIn(String host, String[] list) {
        for (String d : list) {
            if (host.equals(d) || host.endsWith(d) && host.length() > d.length() && host.charAt(host.length() - d.length() - 1) == '.') return true;
        }
        return false;
    }

    /** Přibližná registrovatelná doména (eTLD+1). */
    static String base(String host) {
        if (host == null) return "";
        String[] p = host.split("\\.");
        if (p.length <= 2) return host;
        String sld = p[p.length - 2];
        boolean two = p[p.length - 1].length() == 2 && Arrays.asList("co", "com", "org", "net", "gov", "ac", "edu", "or", "ne").contains(sld);
        int n = two ? 3 : 2;
        StringBuilder b = new StringBuilder();
        for (int i = p.length - n; i < p.length; i++) {
            if (b.length() > 0) b.append('.');
            b.append(p[i]);
        }
        return b.toString();
    }

    static final class Engine {
        int version;
        final HashSet<String> blockHosts = new HashSet<>();
        final HashMap<String, Rule[]> block = new HashMap<>(), allow = new HashMap<>();
        Rule[] blockAny = new Rule[0], allowAny = new Rule[0];
        final HashSet<String> genericHideHosts = new HashSet<>();
        final List<String> generic = new ArrayList<>();
        final HashMap<String, List<String>> hide = new HashMap<>();
        final HashMap<String, Set<String>> unhide = new HashMap<>();
        /** Obecná pravidla podle třídy / id na začátku selektoru (vkládají se, jen když prvek na stránce je). */
        final HashMap<String, List<String>> genKeyed = new HashMap<>();
        /** Ostatní obecná pravidla (atributy apod.) – vkládají se vždy. */
        final List<String> genComplex = new ArrayList<>();
        int netCount, cosCount;

        private volatile String lastPage;
        private volatile boolean lastPageAllowed;

        /** Stránka s výjimkou @@…$document – na ní se neblokuje nic. */
        boolean pageAllowed(String pageUrl) {
            if (pageUrl == null) return false;
            if (pageUrl.equals(lastPage)) return lastPageAllowed;
            boolean a = pageAllowed0(pageUrl);
            lastPageAllowed = a;
            lastPage = pageUrl;
            return a;
        }

        private boolean pageAllowed0(String pageUrl) {
            String u = pageUrl.toLowerCase(Locale.ROOT);
            Uri p = Uri.parse(pageUrl);
            String h = p.getHost();
            if (h == null) return false;
            int hs = u.indexOf(h);
            if (hs < 0) return false;
            Rule r = find(allow, allowAny, u, hs, hs + h.length(), T_DOC, false, h.toLowerCase(Locale.ROOT), true);
            return r != null && r.special == 1;
        }

        boolean shouldBlock(String url, String host, String pageHost, int type) {
            return why(url, host, pageHost, type) != null;
        }

        /** Proč se požadavek blokuje (pravidlo), nebo null = neblokuje se. */
        String why(String url, String host, String pageHost, int type) {
            if (host == null) return null;
            String u = url.toLowerCase(Locale.ROOT);
            String h = host.toLowerCase(Locale.ROOT);
            int hs = u.indexOf("://");
            hs = hs < 0 ? 0 : hs + 3;
            int at = u.indexOf('@', hs);
            int slash = u.indexOf('/', hs);
            if (at >= 0 && (slash < 0 || at < slash)) hs = at + 1;
            int he = hs + h.length();
            if (!u.startsWith(h, hs)) {
                hs = u.indexOf(h);
                if (hs < 0) return null;
                he = hs + h.length();
            }
            boolean third = pageHost != null && !base(h).equals(base(pageHost));
            Rule hit = null;
            String hostHit = null;
            for (String x = h; ; ) {
                if (blockHosts.contains(x)) {
                    hostHit = x;
                    break;
                }
                int d = x.indexOf('.');
                if (d < 0) break;
                x = x.substring(d + 1);
            }
            if (hostHit == null) {
                hit = find(block, blockAny, u, hs, he, type, third, pageHost, false);
                if (hit == null) return null;
                if (hit.important) return hit.text;
            }
            if (find(allow, allowAny, u, hs, he, type, third, pageHost, false) != null) return null;
            return hostHit != null ? "||" + hostHit + "^" : hit.text;
        }

        private static Rule find(HashMap<String, Rule[]> idx, Rule[] any, String u, int hs, int he, int type,
                                 boolean third, String page, boolean docOnly) {
            int n = u.length();
            int i = 0;
            while (i < n) {
                char c = u.charAt(i);
                if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '%')) {
                    i++;
                    continue;
                }
                int s = i;
                while (i < n) {
                    c = u.charAt(i);
                    if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '%')) break;
                    i++;
                }
                if (i - s < 3) continue;
                Rule[] rs = idx.get(u.substring(s, i));
                if (rs == null) continue;
                for (Rule r : rs) {
                    if (docOnly && r.special == 0) continue;
                    if (r.matches(u, hs, he, type, third, page)) return r;
                }
            }
            for (Rule r : any) {
                if (docOnly && r.special == 0) continue;
                if (r.matches(u, hs, he, type, third, page)) return r;
            }
            return null;
        }

        /** Selektory ke schování na webu a obecné selektory, které tam mají výjimku. */
        String[][] cosmetic(String host) {
            LinkedHashSet<String> on = new LinkedHashSet<>();
            HashSet<String> off = new HashSet<>();
            for (String x = host; x != null; ) {
                List<String> l = hide.get(x);
                if (l != null) on.addAll(l);
                Set<String> s = unhide.get(x);
                if (s != null) off.addAll(s);
                int d = x.indexOf('.');
                x = d < 0 ? null : x.substring(d + 1);
            }
            on.removeAll(off);
            List<String> genOff = new ArrayList<>();
            for (String s : off) if (genericSet.contains(s)) genOff.add(s);
            return new String[][]{on.toArray(new String[0]), genOff.toArray(new String[0])};
        }

        final HashSet<String> genericSet = new HashSet<>();

        boolean genericHidden(String host) {
            for (String x = host; x != null; ) {
                if (genericHideHosts.contains(x)) return true;
                int d = x.indexOf('.');
                x = d < 0 ? null : x.substring(d + 1);
            }
            return false;
        }
    }

    // =================================================================== čtení seznamů

    private static final Pattern TOKEN = Pattern.compile("[a-z0-9%]{3,}");
    private static final Set<String> BAD_TOKENS = new HashSet<>(Arrays.asList(
            "http", "https", "www", "com", "net", "org", "html", "php", "js", "jpg", "png", "gif", "css", "static", "cdn", "assets", "img", "images"));
    private static final String[] PROCEDURAL = {":has-text(", ":-abp-", ":upward(", ":xpath(", ":matches-css", ":min-text-length(",
            ":watch-attr(", ":remove(", ":style(", ":matches-path(", ":matches-attr(", ":others(", ":matches-media(", ":if(",
            ":if-not(", ":nth-ancestor(", ":remove-attr(", ":remove-class(", ":matches-prop(", ":shadow("};

    static final class Builder {
        final HashMap<String, List<Rule>> block = new HashMap<>(), allow = new HashMap<>();
        final List<Rule> blockAny = new ArrayList<>(), allowAny = new ArrayList<>();
        final HashSet<String> blockHosts = new HashSet<>();
        final HashSet<String> genericHideHosts = new HashSet<>();
        final LinkedHashSet<String> generic = new LinkedHashSet<>();
        final HashSet<String> genericExc = new HashSet<>();
        final HashMap<String, List<String>> hide = new HashMap<>();
        final HashMap<String, Set<String>> unhide = new HashMap<>();
        final HashSet<String> badfilters = new HashSet<>();
        int count;

        void read(InputStream in) throws Exception {
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            List<String> lines = new ArrayList<>();
            ArrayDeque<Boolean> cond = new ArrayDeque<>();
            boolean active = true;
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                // podmínky uBlocku (!#if env_firefox … !#endif)
                if (line.startsWith("!#if ")) {
                    cond.push(active);
                    active = active && env(line.substring(5).trim());
                    continue;
                }
                if (line.startsWith("!#else")) {
                    boolean outer = cond.isEmpty() || cond.peek();
                    active = outer && !active;
                    continue;
                }
                if (line.startsWith("!#endif")) {
                    active = cond.isEmpty() || cond.pop();
                    continue;
                }
                if (!active || line.startsWith("!") || line.startsWith("[")) continue;
                if (line.contains("badfilter")) {
                    String bf = line.replace(",badfilter", "").replace("$badfilter,", "").replace("$badfilter", "");
                    if (!bf.equals(line)) {
                        badfilters.add(bf);
                        continue;
                    }
                }
                lines.add(line);
            }
            for (String l : lines) {
                if (badfilters.contains(l)) continue;
                try {
                    parse(l);
                } catch (Exception ignored) {
                }
            }
        }

        private static boolean env(String expr) {
            // jednoduché výrazy: env_x, !env_x, a && b, a || b
            if (expr.contains("||")) {
                for (String p : expr.split("\\|\\|")) if (env(p.trim())) return true;
                return false;
            }
            if (expr.contains("&&")) {
                for (String p : expr.split("&&")) if (!env(p.trim())) return false;
                return true;
            }
            boolean neg = expr.startsWith("!");
            String k = (neg ? expr.substring(1) : expr).replace("(", "").replace(")", "").trim();
            boolean v = k.equals("env_chromium") || k.equals("env_mobile") || k.equals("env_mv2");
            return neg != v;
        }

        void parse(String l) {
            int cs = cosmeticSep(l);
            if (cs >= 0) {
                cosmetic(l, cs);
                return;
            }
            if (l.contains("#?#") || l.contains("#$#") || l.contains("#%#") || l.contains("#@?#") || l.contains("#@$#")) return;
            network(l);
        }

        /** Index „##“ nebo „#@#“ (doménová část nesmí obsahovat / ani |). */
        private static int cosmeticSep(String l) {
            int i = l.indexOf('#');
            while (i >= 0 && i < l.length() - 1) {
                char n = l.charAt(i + 1);
                if (n == '#' || n == '@' && l.startsWith("#@#", i)) {
                    String dom = l.substring(0, i);
                    if (dom.indexOf('/') >= 0 || dom.indexOf('|') >= 0 || dom.indexOf('$') >= 0) return -1;
                    return i;
                }
                if (n == '?' || n == '$' || n == '%') return -1;
                i = l.indexOf('#', i + 1);
            }
            return -1;
        }

        private void cosmetic(String l, int i) {
            boolean exc = l.startsWith("#@#", i);
            String sel = l.substring(i + (exc ? 3 : 2)).trim();
            if (sel.isEmpty() || sel.startsWith("+js(") || sel.startsWith("^") || sel.startsWith("+")) return;
            for (String p : PROCEDURAL) if (sel.contains(p)) return;
            if (sel.contains("{") || sel.contains("}")) return;
            String dom = l.substring(0, i).trim().toLowerCase(Locale.ROOT);
            count++;
            if (dom.isEmpty()) {
                if (exc) genericExc.add(sel);
                else generic.add(sel);
                return;
            }
            List<String> pos = new ArrayList<>(), neg = new ArrayList<>();
            for (String d : dom.split(",")) {
                d = d.trim();
                if (d.isEmpty() || d.endsWith(".*") || d.startsWith("/")) continue;
                if (d.startsWith("~")) neg.add(d.substring(1));
                else pos.add(d);
            }
            if (exc) {
                for (String d : pos) unhide.computeIfAbsent(d, k -> new HashSet<>()).add(sel);
                return;
            }
            if (pos.isEmpty()) {
                if (neg.isEmpty()) return;     // jen entity (domena.*) – neumíme
                generic.add(sel);
                for (String d : neg) unhide.computeIfAbsent(d, k -> new HashSet<>()).add(sel);
                return;
            }
            for (String d : pos) hide.computeIfAbsent(d, k -> new ArrayList<>()).add(sel);
            for (String d : neg) unhide.computeIfAbsent(d, k -> new HashSet<>()).add(sel);
        }

        private void network(String l) {
            boolean exc = l.startsWith("@@");
            String s = exc ? l.substring(2) : l;
            String opts = null;
            String raw = l;
            boolean isRegex = s.startsWith("/") && (s.endsWith("/") || s.lastIndexOf("/$") > 0);
            int dollar = isRegex ? s.lastIndexOf("/$") + 1 : s.lastIndexOf('$');
            if (isRegex && dollar == 0) dollar = -1;
            if (dollar > 0 || dollar == 0 && !isRegex) {
                opts = s.substring(dollar + 1);
                s = s.substring(0, dollar);
            }
            Rule r = new Rule();
            r.text = raw;
            int types = 0, notTypes = 0;
            if (opts != null) {
                for (String o : opts.split(",")) {
                    o = o.trim();
                    if (o.isEmpty()) continue;
                    boolean not = o.startsWith("~");
                    String k = not ? o.substring(1) : o;
                    String v = null;
                    int eq = k.indexOf('=');
                    if (eq > 0) {
                        v = k.substring(eq + 1);
                        k = k.substring(0, eq);
                    }
                    k = k.toLowerCase(Locale.ROOT);
                    int t = type(k);
                    if (t > 0) {
                        if (not) notTypes |= t;
                        else types |= t;
                        continue;
                    }
                    switch (k) {
                        case "third-party": case "3p": case "strict3p":
                            r.party = (byte) (not ? 1 : 2);
                            break;
                        case "first-party": case "1p": case "strict1p":
                            r.party = (byte) (not ? 2 : 1);
                            break;
                        case "domain": case "from":
                            if (v == null) return;
                            List<String> inc = new ArrayList<>(), ex = new ArrayList<>();
                            for (String d : v.toLowerCase(Locale.ROOT).split("\\|")) {
                                if (d.isEmpty() || d.endsWith(".*") || d.startsWith("/")) continue;
                                if (d.startsWith("~")) ex.add(d.substring(1));
                                else inc.add(d);
                            }
                            if (inc.isEmpty() && ex.isEmpty()) return;
                            if (!inc.isEmpty()) r.inc = inc.toArray(new String[0]);
                            if (!ex.isEmpty()) r.exc = ex.toArray(new String[0]);
                            break;
                        case "important":
                            r.important = true;
                            break;
                        case "match-case": case "all": case "redirect": case "rewrite": case "empty": case "mp4":
                            break;
                        case "document": case "doc":
                            if (exc) r.special = 1;
                            else return;                    // hlavní stránky se neblokují
                            break;
                        case "generichide": case "ghide": case "elemhide": case "ehide":
                            if (!exc) return;
                            r.special = 2;
                            break;
                        default:
                            return;                         // csp, removeparam, redirect-rule, popup, header … – přeskočit
                    }
                }
            }
            if (types != 0) r.types = types;
            if (notTypes != 0) r.types = (types != 0 ? types : T_ALL) & ~notTypes;
            if (r.special == 1) r.types = T_DOC;
            if (r.types == 0) return;
            // pravidlo pro schovávání bez obecných pravidel na webu (@@||web^$generichide)
            if (r.special == 2) {
                String h = plainHost(s);
                if (h != null) genericHideHosts.add(h);
                return;
            }
            String p = s.toLowerCase(Locale.ROOT);
            String token = null;
            if (isRegex) {
                if (p.length() < 3) return;
                try {
                    r.regex = Pattern.compile(s.substring(1, s.length() - 1), Pattern.CASE_INSENSITIVE);
                } catch (Exception e) {
                    return;
                }
                r.segs = new String[0];
            } else {
                if (p.startsWith("||")) {
                    r.hostAnchor = true;
                    p = p.substring(2);
                } else if (p.startsWith("|")) {
                    r.startAnchor = true;
                    p = p.substring(1);
                }
                if (p.endsWith("|")) {
                    r.endAnchor = true;
                    p = p.substring(0, p.length() - 1);
                }
                if (p.startsWith("*")) r.leadWild = true;
                if (p.endsWith("*")) r.endAnchor = false;
                // jen doména bez voleb → rychlá množina
                if (!exc && r.hostAnchor && opts == null && p.endsWith("^") && p.indexOf('^') == p.length() - 1) {
                    String h = p.substring(0, p.length() - 1);
                    if (h.matches("[a-z0-9.-]+") && h.contains(".")) {
                        blockHosts.add(h);
                        count++;
                        return;
                    }
                }
                if (p.isEmpty() && r.inc == null && r.types == T_ALL) return;    // příliš obecné
                List<String> segs = new ArrayList<>();
                for (String x : p.split("\\*")) if (!x.isEmpty()) segs.add(x);
                r.segs = segs.toArray(new String[0]);
                token = token(p, r);
            }
            count++;
            if (token == null) (exc ? allowAny : blockAny).add(r);
            else (exc ? allow : block).computeIfAbsent(token, k -> new ArrayList<>(2)).add(r);
        }

        private static String plainHost(String s) {
            String p = s.toLowerCase(Locale.ROOT);
            if (p.startsWith("||")) p = p.substring(2);
            if (p.endsWith("^")) p = p.substring(0, p.length() - 1);
            return p.matches("[a-z0-9.-]+") ? p : null;
        }

        /** Nejdelší celé slovo vzoru, podle kterého se pravidlo hledá. */
        private static String token(String p, Rule r) {
            java.util.regex.Matcher m = TOKEN.matcher(p);
            String best = null;
            while (m.find()) {
                int s = m.start(), e = m.end();
                boolean leftOk = s == 0 ? (r.hostAnchor || r.startAnchor) : p.charAt(s - 1) != '*';
                boolean rightOk = e == p.length() ? r.endAnchor : p.charAt(e) != '*';
                if (!leftOk || !rightOk) continue;
                String t = m.group();
                if (BAD_TOKENS.contains(t)) continue;
                if (best == null || t.length() > best.length()) best = t;
            }
            return best;
        }

        private static int type(String k) {
            switch (k) {
                case "script": return T_SCRIPT;
                case "image": return T_IMAGE;
                case "stylesheet": case "css": return T_CSS;
                case "xmlhttprequest": case "xhr": return T_XHR;
                case "subdocument": case "frame": return T_FRAME;
                case "font": return T_FONT;
                case "media": return T_MEDIA;
                case "object": case "object-subrequest": return T_OBJECT;
                case "ping": case "beacon": return T_PING;
                case "websocket": return T_SOCKET;
                case "other": return T_OTHER;
                default: return 0;
            }
        }

        Engine build() {
            Engine e = new Engine();
            e.blockHosts.addAll(blockHosts);
            for (Map.Entry<String, List<Rule>> x : block.entrySet()) e.block.put(x.getKey(), x.getValue().toArray(new Rule[0]));
            for (Map.Entry<String, List<Rule>> x : allow.entrySet()) e.allow.put(x.getKey(), x.getValue().toArray(new Rule[0]));
            e.blockAny = blockAny.toArray(new Rule[0]);
            e.allowAny = allowAny.toArray(new Rule[0]);
            e.genericHideHosts.addAll(genericHideHosts);
            generic.removeAll(genericExc);
            e.generic.addAll(generic);
            e.genericSet.addAll(generic);
            for (String sel : generic) {
                String k = key(sel);
                if (k == null) e.genComplex.add(sel);
                else e.genKeyed.computeIfAbsent(k, x -> new ArrayList<>(1)).add(sel);
            }
            e.hide.putAll(hide);
            e.unhide.putAll(unhide);
            e.netCount = blockHosts.size() + blockAny.size() + allowAny.size();
            for (List<Rule> l : block.values()) e.netCount += l.size();
            for (List<Rule> l : allow.values()) e.netCount += l.size();
            e.cosCount = generic.size();
            for (List<String> l : hide.values()) e.cosCount += l.size();
            return e;
        }
    }

    /** Klíč selektoru (".trida" / "#id" na začátku, případně za názvem značky), nebo null. */
    static String key(String sel) {
        int n = sel.length(), i = 0;
        while (i < n && (sel.charAt(i) >= 'a' && sel.charAt(i) <= 'z' || sel.charAt(i) >= 'A' && sel.charAt(i) <= 'Z' || sel.charAt(i) >= '0' && sel.charAt(i) <= '9')) i++;
        if (i >= n) return null;
        char c = sel.charAt(i);
        if (c != '.' && c != '#') return null;
        int s = i + 1, e = s;
        while (e < n) {
            char x = sel.charAt(e);
            if (x >= 'a' && x <= 'z' || x >= 'A' && x <= 'Z' || x >= '0' && x <= '9' || x == '-' || x == '_') e++;
            else break;
        }
        if (e == s) return null;
        if (e < n && sel.charAt(e) == '\\') return null;     // escapovaný znak v názvu – nejde spolehlivě
        // seznam selektorů oddělený čárkou by klíčem nešel – raději vždy
        if (sel.indexOf(',') >= 0) return null;
        return c + sel.substring(s, e);
    }

    /**
     * Skript na začátek každé stránky (nezávisí na seznamech – pravidla si bere přes PNetLite):
     * schování zablokovaných obrázků a rámců, styly webu a obecná pravidla jen pro třídy a id, které
     * na stránce opravdu jsou (jako uBlock). Styly jsou adoptedStyleSheets – do DOM stránky nic nepřibude.
     */
    static final String START_SCRIPT = "(function(){if(window.__pnetCos)return;window.__pnetCos=1;"
            + "var B=window.PNetLite;"
            + "var hide=function(el){try{el.style.setProperty('display','none','important')}catch(x){}};"
            + "var blk=function(u){try{return u&&B&&B.wasBlocked(u)}catch(x){return false}};"
            + "document.addEventListener('error',function(ev){var el=ev.target;if(el&&el.tagName==='IMG'&&blk(el.currentSrc||el.src))hide(el)},true);"
            + "document.addEventListener('load',function(ev){var el=ev.target;if(el&&(el.tagName==='IFRAME'||el.tagName==='EMBED'||el.tagName==='OBJECT')&&blk(el.src||el.data))hide(el)},true);"
            + "if(window!==window.top||!B||!B.cos)return;"
            + "var host=location.hostname,info;try{info=JSON.parse(B.cos(host))}catch(x){return}"
            + "var sh;try{sh=new CSSStyleSheet()}catch(x){return}"
            + "var attach=function(){try{var a=document.adoptedStyleSheets;if(a.indexOf(sh)<0)document.adoptedStyleSheets=a.concat([sh])}catch(x){}};"
            + "var add=function(css){if(!css)return;var l=css.split('\\n');for(var i=0;i<l.length;i++){if(!l[i])continue;try{sh.insertRule(l[i],sh.cssRules.length)}catch(x){}}};"
            + "window.__pnetSheet=sh;add(info.css);attach();"
            + "if(!info.gen)return;"
            + "var seen=new Set(),q=[],last=0,timer=0;"
            + "var tok=function(t){if(!seen.has(t)){seen.add(t);q.push(t)}};"
            + "var col=function(e){if(e.id&&typeof e.id==='string')tok('#'+e.id);var c=e.classList;if(c)for(var i=0;i<c.length;i++)tok('.'+c[i])};"
            + "var scan=function(r){if(r.nodeType!==1)return;col(r);var a=r.querySelectorAll('[id],[class]');for(var i=0;i<a.length;i++)col(a[i])};"
            + "var flush=function(){timer=0;last=Date.now();if(!q.length)return;var t=q.join(' ');q=[];try{add(B.cosGen(host,t))}catch(x){}attach()};"
            + "var later=function(){if(!q.length||timer)return;var w=100-(Date.now()-last);if(w<=0)flush();else timer=setTimeout(flush,w)};"
            + "new MutationObserver(function(ms){for(var i=0;i<ms.length;i++){var m=ms[i];"
            + "if(m.type==='attributes'){if(m.target.nodeType===1)col(m.target)}else{var a=m.addedNodes;for(var j=0;j<a.length;j++)scan(a[j])}}later()})"
            + ".observe(document,{childList:true,subtree:true,attributes:true,attributeFilter:['class','id']});"
            + "if(document.documentElement)scan(document.documentElement);flush();"
            + "document.addEventListener('DOMContentLoaded',function(){attach();if(document.documentElement)scan(document.documentElement);flush()},{once:true});"
            + "})();";

    /** Obecná pravidla s výjimkou na webu (#@#). */
    static Set<String> genericOff(Engine e, String host) {
        HashSet<String> off = new HashSet<>();
        for (String x = host; x != null; ) {
            Set<String> s = e.unhide.get(x);
            if (s != null) off.addAll(s);
            int d = x.indexOf('.');
            x = d < 0 ? null : x.substring(d + 1);
        }
        return off;
    }

    /** CSS pro tokeny (".trida", "#id") nalezené na stránce – jedno pravidlo na řádek. */
    static String genFor(Engine e, String tokens, Set<String> off) {
        StringBuilder css = new StringBuilder();
        for (String t : tokens.split(" ")) {
            List<String> l = e.genKeyed.get(t);
            if (l == null) continue;
            for (String s : l) if (!off.contains(s)) css.append(s).append("{display:none!important}\n");
        }
        return css.toString();
    }

    /** Typ požadavku z hlaviček a přípony (WebView ho přímo neřekne). */
    static int requestType(Uri url, Map<String, String> headers) {
        String dest = null, accept = null;
        if (headers != null) {
            for (Map.Entry<String, String> h : headers.entrySet()) {
                if (h.getKey() == null) continue;
                if (h.getKey().equalsIgnoreCase("Sec-Fetch-Dest")) dest = h.getValue();
                else if (h.getKey().equalsIgnoreCase("Accept")) accept = h.getValue();
            }
        }
        if (dest != null) {
            switch (dest) {
                case "script": case "worker": case "sharedworker": case "serviceworker": return T_SCRIPT;
                case "style": return T_CSS;
                case "image": return T_IMAGE;
                case "iframe": case "frame": case "document": return T_FRAME;
                case "font": return T_FONT;
                case "audio": case "video": case "track": return T_MEDIA;
                case "object": case "embed": return T_OBJECT;
                case "empty": return T_XHR | T_OTHER;
                default: break;
            }
        }
        if (accept != null) {
            if (accept.startsWith("text/css")) return T_CSS;
            if (accept.startsWith("image/")) return T_IMAGE;
            if (accept.startsWith("text/html")) return T_FRAME;
        }
        String path = url.getPath();
        if (path != null) {
            String p = path.toLowerCase(Locale.ROOT);
            if (p.endsWith(".js") || p.endsWith(".mjs")) return T_SCRIPT;
            if (p.endsWith(".css")) return T_CSS;
            int dot = p.lastIndexOf('.');
            String ext = dot < 0 || p.indexOf('/', dot) >= 0 ? "" : p.substring(dot + 1);
            switch (ext) {
                case "png": case "jpg": case "jpeg": case "gif": case "webp": case "svg": case "avif": case "ico": case "bmp":
                    return T_IMAGE;
                case "woff": case "woff2": case "ttf": case "otf": case "eot":
                    return T_FONT;
                case "mp4": case "webm": case "m3u8": case "mp3": case "ogg": case "m4a": case "ts":
                    return T_MEDIA;
                default:
                    break;
            }
        }
        return T_UNKNOWN;
    }
}
