package cz.peki.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Jedno „rozšíření“: uživatelský skript (.user.js, formát Greasemonkey/Tampermonkey)
 * nebo uživatelský styl (.user.css, formát Stylus / UserStyles.world, i obyčejné CSS).
 */
final class UserExt {
    static final String JS = "js";
    static final String CSS = "css";

    String id;
    String type;
    String name;
    String version = "";
    String description = "";
    String updateUrl;
    String downloadUrl;
    String source;          // adresa, odkud se instalovalo (null = ze souboru)
    String runAt = "document-end";
    String error;           // důvod, proč nejde použít
    boolean enabled = true;
    long updated;
    String code;            // kód skriptu (v paměti, ať se nečte při každé stránce)
    String req;             // spojené @require knihovny

    final List<Pattern> include = new ArrayList<>();
    final List<Pattern> exclude = new ArrayList<>();
    final List<String> includeJs = new ArrayList<>();   // stejné vzory jako regulární výrazy pro JavaScript
    final List<String> excludeJs = new ArrayList<>();
    final List<String> requires = new ArrayList<>();
    final List<String> matchText = new ArrayList<>();   // pro zobrazení v seznamu

    /** Části stylu: podmínky (domain/url/url-prefix/regexp) a CSS. Prázdné podmínky = všude. */
    static final class Section {
        final List<String[]> conds = new ArrayList<>();
        String css;
    }

    final List<Section> sections = new ArrayList<>();

    // ------------------------------------------------------------------ skript

    static UserExt parseJs(String code) {
        UserExt e = new UserExt();
        e.type = JS;
        int start = code.indexOf("==UserScript==");
        int end = code.indexOf("==/UserScript==");
        if (start < 0 || end < start) {
            e.error = "Chybí hlavička ==UserScript==";
            return e;
        }
        for (String raw : code.substring(start, end).split("\n")) {
            String l = raw.trim();
            if (!l.startsWith("//")) continue;
            l = l.substring(2).trim();
            if (!l.startsWith("@")) continue;
            int sp = firstSpace(l);
            String key = sp < 0 ? l.substring(1) : l.substring(1, sp);
            String val = sp < 0 ? "" : l.substring(sp).trim();
            switch (key) {
                case "name":
                    if (e.name == null) e.name = val;
                    break;
                case "version":
                    e.version = val;
                    break;
                case "description":
                    if (e.description.isEmpty()) e.description = val;
                    break;
                case "match":
                    String m = matchPattern(val);
                    if (m != null) {
                        e.addPattern(true, m);
                        e.matchText.add(val);
                    }
                    break;
                case "include":
                    e.addPattern(true, glob(val));
                    e.matchText.add(val);
                    break;
                case "exclude":
                    e.addPattern(false, glob(val));
                    break;
                case "exclude-match":
                    String x = matchPattern(val);
                    if (x != null) e.addPattern(false, x);
                    break;
                case "run-at":
                    e.runAt = val;
                    break;
                case "require":
                    e.requires.add(val);
                    break;
                case "updateURL":
                    e.updateUrl = val;
                    break;
                case "downloadURL":
                    e.downloadUrl = val;
                    break;
            }
        }
        if (e.name == null || e.name.isEmpty()) e.name = "Bez názvu";
        return e;
    }

    boolean matches(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return false;
        for (Pattern p : exclude) if (p.matcher(url).find()) return false;
        if (include.isEmpty()) return true;
        for (Pattern p : include) if (p.matcher(url).find()) return true;
        return false;
    }

    /** Přidá vzor (regulární výraz platný v Javě i v JavaScriptu, bez rozlišení velikosti písmen). */
    private void addPattern(boolean inc, String re) {
        Pattern p;
        try {
            p = Pattern.compile(re, Pattern.CASE_INSENSITIVE);
        } catch (Exception ex) {
            return;
        }
        (inc ? include : exclude).add(p);
        (inc ? includeJs : excludeJs).add(re);
    }

    /** Vzor @match: scheme://host/cesta s hvězdičkami, nebo &lt;all_urls&gt;. */
    static String matchPattern(String p) {
        if (p.equals("<all_urls>")) return "^https?://";
        int sep = p.indexOf("://");
        if (sep < 0) return null;
        String scheme = p.substring(0, sep);
        String rest = p.substring(sep + 3);
        int slash = rest.indexOf('/');
        String host = slash < 0 ? rest : rest.substring(0, slash);
        String path = slash < 0 ? "/*" : rest.substring(slash);
        StringBuilder re = new StringBuilder("^");
        re.append(scheme.equals("*") ? "https?" : quote(scheme)).append("://");
        if (host.equals("*")) re.append("[^/]*");
        else if (host.startsWith("*.")) re.append("(?:[^/]*\\.)?").append(quote(host.substring(2)));
        else re.append(quote(host));
        re.append("(?::\\d+)?");
        re.append(wild(path)).append('$');
        return re.toString();
    }

    /** Vzor @include: glob s * (nebo /regex/). */
    static String glob(String g) {
        if (g.length() > 2 && g.startsWith("/") && g.endsWith("/")) return g.substring(1, g.length() - 1);
        if (g.equals("*")) return "^https?://";
        return "^" + wild(g) + "$";
    }

    /** Escapování znaků regulárního výrazu – funguje v Javě i v JavaScriptu (na rozdíl od \\Q…\\E). */
    static String quote(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ("\\^$.|?*+()[]{}/-".indexOf(c) >= 0) b.append('\\');
            b.append(c);
        }
        return b.toString();
    }

    private static String wild(String s) {
        StringBuilder b = new StringBuilder();
        String[] parts = s.split("\\*", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) b.append(".*");
            if (!parts[i].isEmpty()) b.append(quote(parts[i]));
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ styl

    static UserExt parseCss(String code, String fallbackName) {
        UserExt e = new UserExt();
        e.type = CSS;
        e.runAt = "document-start";
        String body = code;
        int start = code.indexOf("==UserStyle==");
        int end = code.indexOf("==/UserStyle==");
        if (start >= 0 && end > start) {
            for (String raw : code.substring(start, end).split("\n")) {
                String l = raw.trim();
                if (!l.startsWith("@")) continue;
                int sp = firstSpace(l);
                String key = sp < 0 ? l.substring(1) : l.substring(1, sp);
                String val = sp < 0 ? "" : l.substring(sp).trim();
                switch (key) {
                    case "name":
                        e.name = val;
                        break;
                    case "version":
                        e.version = val;
                        break;
                    case "description":
                        e.description = val;
                        break;
                    case "updateURL":
                        e.updateUrl = val;
                        break;
                    case "preprocessor":
                        String pp = val.toLowerCase(Locale.ROOT);
                        if (!pp.equals("default") && !pp.equals("uso")) {
                            e.error = "Preprocesor „" + val + "“ zatím neumím";
                        }
                        break;
                }
            }
            // vyhodit komentář s hlavičkou
            int cStart = code.lastIndexOf("/*", start);
            int cEnd = code.indexOf("*/", end);
            if (cStart >= 0 && cEnd > 0) body = code.substring(0, cStart) + code.substring(cEnd + 2);
        }
        if (e.name == null || e.name.isEmpty()) e.name = fallbackName != null ? fallbackName : "Bez názvu";
        parseSections(e, body);
        return e;
    }

    private static final Pattern COND = Pattern.compile("(domain|url-prefix|url|regexp)\\s*\\(\\s*(?:\"((?:[^\"\\\\]|\\\\.)*)\"|'((?:[^'\\\\]|\\\\.)*)'|([^)]*))\\s*\\)");

    private static void parseSections(UserExt e, String css) {
        StringBuilder global = new StringBuilder();
        int i = 0;
        int n = css.length();
        while (i < n) {
            int at = css.indexOf("@-moz-document", i);
            if (at < 0) {
                global.append(css, i, n);
                break;
            }
            global.append(css, i, at);
            int open = css.indexOf('{', at);
            if (open < 0) break;
            int close = matchBrace(css, open);
            if (close < 0) close = n - 1;
            Section s = new Section();
            Matcher m = COND.matcher(css.substring(at + 14, open));
            while (m.find()) {
                String v = m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4).trim();
                v = v.replace("\\\\", "\\");
                s.conds.add(new String[]{m.group(1), v});
                if (!m.group(1).equals("regexp")) e.matchText.add(m.group(1) + ": " + v);
                else e.matchText.add("regexp: " + v);
            }
            s.css = css.substring(open + 1, close);
            e.sections.add(s);
            i = close + 1;
        }
        String g = global.toString().replaceAll("(?s)/\\*.*?\\*/", "").trim();
        if (!g.isEmpty()) {
            Section s = new Section();
            s.css = global.toString();
            e.sections.add(s);
            e.matchText.add("všude");
        }
    }

    /** Párová závorka – přeskakuje řetězce a komentáře. */
    private static int matchBrace(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                if (end < 0) return -1;
                i = end + 1;
            } else if (c == '"' || c == '\'') {
                for (i++; i < s.length() && s.charAt(i) != c; i++) if (s.charAt(i) == '\\') i++;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                if (--depth == 0) return i;
            }
        }
        return -1;
    }

    /** CSS, které se má na dané adrese použít (prázdné = nic). */
    String cssFor(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return "";
        String host = android.net.Uri.parse(url).getHost();
        StringBuilder b = new StringBuilder();
        for (Section s : sections) {
            if (s.conds.isEmpty() || sectionMatches(s, url, host)) b.append(s.css).append('\n');
        }
        return b.toString();
    }

    private static boolean sectionMatches(Section s, String url, String host) {
        for (String[] c : s.conds) {
            switch (c[0]) {
                case "domain":
                    if (host != null && (host.equals(c[1]) || host.endsWith("." + c[1]))) return true;
                    break;
                case "url":
                    if (url.equals(c[1])) return true;
                    break;
                case "url-prefix":
                    if (url.startsWith(c[1])) return true;
                    break;
                case "regexp":
                    try {
                        if (Pattern.compile(c[1]).matcher(url).matches()) return true;
                    } catch (Exception ignored) {
                    }
                    break;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ společné

    /** Porovnání verzí „1.2.10“ vs „1.2.9“; vrací &gt; 0, když je a novější. */
    static int compareVersions(String a, String b) {
        String[] x = a.split("[^0-9]+");
        String[] y = b.split("[^0-9]+");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length && !x[i].isEmpty() ? parse(x[i]) : 0;
            long q = i < y.length && !y[i].isEmpty() ? parse(y[i]) : 0;
            if (p != q) return p > q ? 1 : -1;
        }
        return 0;
    }

    private static long parse(String s) {
        try {
            return Long.parseLong(s.length() > 15 ? s.substring(0, 15) : s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int firstSpace(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isWhitespace(s.charAt(i))) return i;
        return -1;
    }

    /** Je adresa instalační odkaz na skript nebo styl? Vrací typ, nebo null. */
    static String installType(String url) {
        if (url == null) return null;
        String path = android.net.Uri.parse(url).getPath();
        if (path == null) return null;
        path = path.toLowerCase(Locale.ROOT);
        if (path.endsWith(".user.js")) return JS;
        if (path.endsWith(".user.css")) return CSS;
        return null;
    }
}
