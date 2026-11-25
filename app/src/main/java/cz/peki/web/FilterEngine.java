package cz.peki.web;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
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
 * Jádro blokování kompatibilní se syntaxí uBlock Origin / Adblock Plus:
 * <ul>
 *   <li>síťová pravidla včetně cest, kotev ({@code ||}, {@code |}), {@code ^}, {@code *}, /regulárních výrazů/
 *       a voleb {@code domain= to= denyallow= method= 1p 3p important match-case redirect badfilter} a typů zdrojů,</li>
 *   <li>výjimky {@code @@} včetně {@code $document}, {@code $generichide}, {@code $elemhide}, {@code $specifichide},</li>
 *   <li>skrývání prvků {@code ##} / {@code #@#} (obecné i pro weby, entity {@code example.*}, {@code :style()}, {@code :remove()}),</li>
 *   <li>skriptlety {@code ##+js(…)} / {@code #@#+js(…)},</li>
 *   <li>předzpracování {@code !#if … !#else … !#endif}; {@code !#include} řeší stahování.</li>
 * </ul>
 * Čistá Java (bez Androidu), ať jde testovat mimo telefon.
 */
final class FilterEngine {

    // ------------------------------------------------------------------ typy zdrojů

    static final int SCRIPT = 1, IMAGE = 1 << 1, STYLESHEET = 1 << 2, XHR = 1 << 3, SUBDOCUMENT = 1 << 4,
            MEDIA = 1 << 5, FONT = 1 << 6, OBJECT = 1 << 7, PING = 1 << 8, WEBSOCKET = 1 << 9, OTHER = 1 << 10;
    static final int ALL_TYPES = (1 << 11) - 1;
    /**
     * Typ se nepodařilo zjistit (typicky fetch/XHR nebo skript bez přípony). Bereme ho jako skript, XHR
     * nebo „other“ – ne jako ping, obrázek apod., jinak by třeba „||seznam.cz^$ping“ shodilo celý web.
     */
    static final int UNKNOWN = SCRIPT | XHR | OTHER;

    private static final Map<String, Integer> TYPE_NAMES = new HashMap<>();

    static {
        TYPE_NAMES.put("script", SCRIPT);
        TYPE_NAMES.put("image", IMAGE);
        TYPE_NAMES.put("stylesheet", STYLESHEET);
        TYPE_NAMES.put("css", STYLESHEET);
        TYPE_NAMES.put("xmlhttprequest", XHR);
        TYPE_NAMES.put("xhr", XHR);
        TYPE_NAMES.put("subdocument", SUBDOCUMENT);
        TYPE_NAMES.put("frame", SUBDOCUMENT);
        TYPE_NAMES.put("media", MEDIA);
        TYPE_NAMES.put("font", FONT);
        TYPE_NAMES.put("object", OBJECT);
        TYPE_NAMES.put("object-subrequest", OBJECT);
        TYPE_NAMES.put("ping", PING);
        TYPE_NAMES.put("beacon", PING);
        TYPE_NAMES.put("websocket", WEBSOCKET);
        TYPE_NAMES.put("other", OTHER);
        TYPE_NAMES.put("all", ALL_TYPES);
    }

    // ------------------------------------------------------------------ síťová pravidla

    static final class NetRule {
        String raw;             // text pravidla bez @@ (kvůli $badfilter)
        String pattern;         // vzor ve tvaru ABP
        boolean exception;
        boolean important;
        boolean matchCase;
        int types;              // 0 = všechny
        int thirdParty;         // 0 = jedno, 1 = jen cizí, -1 = jen vlastní
        String[] domIncl, domExcl;      // domain= (stránka)
        String[] toIncl, toExcl;        // to= (cíl požadavku)
        String[] denyallow;
        String method;
        String redirect;
        int special;            // u výjimek: DOC / GENERICHIDE / ELEMHIDE / SPECIFICHIDE
        private Pattern re;
        private boolean bad;

        boolean test(String url) {
            if (bad) return false;
            if (re == null) {
                try {
                    re = toRegex(pattern, matchCase);
                } catch (Exception e) {
                    bad = true;
                    return false;
                }
            }
            return re.matcher(url).find();
        }
    }

    static final int DOC = 1, GENERICHIDE = 2, ELEMHIDE = 4, SPECIFICHIDE = 8;

    private final List<NetRule> netRules = new ArrayList<>();
    private final Set<String> badfilters = new HashSet<>();
    private final Map<String, List<NetRule>> byToken = new HashMap<>();
    private final List<NetRule> untokenized = new ArrayList<>();
    private final List<NetRule> specialExceptions = new ArrayList<>();

    // ------------------------------------------------------------------ kosmetika a skriptlety

    static final class CosRule {
        final String selector;      // pro skriptlet: JSON pole argumentů
        final String[] excl;        // ~domény
        final boolean exception;
        final boolean trusted;

        CosRule(String selector, String[] excl, boolean exception, boolean trusted) {
            this.selector = selector;
            this.excl = excl;
            this.exception = exception;
            this.trusted = trusted;
        }
    }

    private final LinkedHashSet<String> genericHide = new LinkedHashSet<>();
    private final Set<String> genericUnhide = new HashSet<>();                    // #@#sel bez domény
    private final List<CosRule> genericWithExcl = new ArrayList<>();               // ~a.cz##sel
    private final Map<String, List<CosRule>> cosByHost = new HashMap<>();          // host nebo „entita.*“
    private final Map<String, List<CosRule>> jsByHost = new HashMap<>();
    private final List<CosRule> jsGenericExceptions = new ArrayList<>();           // #@#+js(...) bez domény
    final Set<String> usedScriptlets = new HashSet<>();

    private int ruleCount;

    int size() {
        return ruleCount;
    }

    // ------------------------------------------------------------------ načtení seznamu

    /**
     * Přidá jeden seznam. {@code trusted} = seznam od uBO (smí používat trusted-* skriptlety).
     * Vrátí počet použitých pravidel.
     */
    int add(Reader in, boolean trusted) throws IOException {
        BufferedReader r = new BufferedReader(in);
        String line;
        int n = 0;
        // !#if – zásobník: aktivní větev?
        ArrayList<Boolean> stack = new ArrayList<>();
        boolean active = true;
        while ((line = r.readLine()) != null) {
            line = line.trim();
            if (line.startsWith("!#if ")) {
                stack.add(active);
                active = active && evalCondition(line.substring(5).trim());
                continue;
            }
            if (line.startsWith("!#else")) {
                if (!stack.isEmpty()) {
                    boolean parent = stack.get(stack.size() - 1);
                    active = parent && !active;
                }
                continue;
            }
            if (line.startsWith("!#endif")) {
                active = stack.isEmpty() || stack.remove(stack.size() - 1);
                continue;
            }
            if (!active) continue;
            if (parse(line, trusted)) n++;
        }
        ruleCount += n;
        return n;
    }

    /** Proměnné prostředí uBO: jsme „Chromium na mobilu“. */
    private static boolean evalCondition(String expr) {
        for (String or : expr.split("\\|\\|")) {
            boolean all = true;
            for (String and : or.split("&&")) {
                String t = and.trim().replace("(", "").replace(")", "");
                boolean neg = t.startsWith("!");
                if (neg) t = t.substring(1).trim();
                boolean v;
                switch (t) {
                    case "env_chromium":
                    case "env_mobile":
                    case "cap_user_stylesheet":
                    case "ext_ublock":
                        v = true;
                        break;
                    default:
                        v = false;      // env_firefox, env_safari, env_mv3, cap_html_filtering, ext_ubol, …
                }
                if (neg) v = !v;
                if (!v) {
                    all = false;
                    break;
                }
            }
            if (all) return true;
        }
        return false;
    }

    private boolean parse(String l, boolean trusted) {
        if (l.isEmpty() || l.startsWith("!") || l.startsWith("[")) return false;

        // kosmetika / skriptlety
        int sep = cosmeticSeparator(l);
        if (sep >= 0) return parseCosmetic(l, sep, trusted);
        if (l.startsWith("#") || l.contains("#$#") || l.contains("#%#") || l.contains("$$")) return false;

        // hosts soubor
        if (l.startsWith("0.0.0.0 ") || l.startsWith("127.0.0.1 ") || l.startsWith("::1 ")) {
            String d = l.substring(l.indexOf(' ') + 1).trim();
            int hash = d.indexOf('#');
            if (hash >= 0) d = d.substring(0, hash).trim();
            if (d.contains(" ") || d.equals("localhost") || !isHostname(d)) return false;
            return addNet("||" + d.toLowerCase(Locale.ROOT) + "^", null, false);
        }
        // holá doména (seznamy domén)
        if (isHostname(l) && l.indexOf('.') > 0 && !l.startsWith("-") && !l.startsWith("_")
                && Character.isLetterOrDigit(l.charAt(l.length() - 1)) && looksLikeDomainList(l)) {
            return addNet("||" + l.toLowerCase(Locale.ROOT) + "^", null, false);
        }

        boolean exception = l.startsWith("@@");
        String body = exception ? l.substring(2) : l;
        String opts = null;
        int dollar = optionsStart(body);
        if (dollar >= 0) {
            opts = body.substring(dollar + 1);
            body = body.substring(0, dollar);
        }
        return addNet(body, opts, exception);
    }

    /** Holé řádky typu „ads.example.com“ bereme jako doménu jen když nemají příponu souboru. */
    private static boolean looksLikeDomainList(String l) {
        String tld = l.substring(l.lastIndexOf('.') + 1);
        return !(tld.equals("js") || tld.equals("gif") || tld.equals("png") || tld.equals("jpg") || tld.equals("html")
                || tld.equals("php") || tld.equals("css") || tld.equals("swf") || tld.equals("jpeg") || tld.equals("webp"));
    }

    /** Pozice „$“ s volbami (poslední, který není součástí /regexu/). */
    private static int optionsStart(String s) {
        if (s.startsWith("/") ) {
            int end = s.lastIndexOf('/');
            int d = s.lastIndexOf('$');
            if (end > 0 && d > end) return d;
            if (end > 0 && d < end) return -1;
        }
        return s.lastIndexOf('$');
    }

    private boolean addNet(String pattern, String opts, boolean exception) {
        NetRule r = new NetRule();
        r.exception = exception;
        r.raw = (pattern + (opts != null ? "$" + opts : "")).trim();
        boolean badfilter = false;
        if (opts != null) {
            int typesOn = 0, typesOff = 0;
            for (String o : splitOptions(opts)) {
                String name = o;
                String val = null;
                int eq = o.indexOf('=');
                if (eq > 0) {
                    name = o.substring(0, eq);
                    val = o.substring(eq + 1);
                }
                boolean neg = name.startsWith("~");
                if (neg) name = name.substring(1);
                Integer t = TYPE_NAMES.get(name);
                if (t != null) {
                    if (neg) typesOff |= t;
                    else typesOn |= t;
                    continue;
                }
                switch (name) {
                    case "third-party":
                    case "3p":
                    case "strict3p":
                        r.thirdParty = neg ? -1 : 1;
                        break;
                    case "first-party":
                    case "1p":
                    case "strict1p":
                        r.thirdParty = neg ? 1 : -1;
                        break;
                    case "domain":
                    case "from": {
                        String[][] d = domainList(val, '|');
                        if (d == null) return false;
                        r.domIncl = d[0];
                        r.domExcl = d[1];
                        break;
                    }
                    case "to": {
                        String[][] d = domainList(val, '|');
                        if (d == null) return false;
                        r.toIncl = d[0];
                        r.toExcl = d[1];
                        break;
                    }
                    case "denyallow":
                        if (val == null) return false;
                        r.denyallow = val.toLowerCase(Locale.ROOT).split("\\|");
                        break;
                    case "method":
                        if (val == null) return false;
                        r.method = val.toUpperCase(Locale.ROOT);
                        break;
                    case "important":
                        r.important = true;
                        break;
                    case "match-case":
                        r.matchCase = true;
                        break;
                    case "badfilter":
                        badfilter = true;
                        break;
                    case "redirect":
                    case "rewrite":
                        r.redirect = val;
                        break;
                    case "empty":
                    case "mp4":
                        r.redirect = name;
                        break;
                    case "redirect-rule":
                        return false;           // jen upravuje už blokované – vynecháme
                    case "document":
                    case "doc":
                        if (!exception) return false;   // blokování celé stránky neděláme
                        r.special |= DOC;
                        break;
                    case "generichide":
                    case "ghide":
                        if (!exception) return false;
                        r.special |= GENERICHIDE;
                        break;
                    case "elemhide":
                    case "ehide":
                        if (!exception) return false;
                        r.special |= ELEMHIDE;
                        break;
                    case "specifichide":
                    case "shide":
                        if (!exception) return false;
                        r.special |= SPECIFICHIDE;
                        break;
                    case "reason":
                    case "_":
                    case "__":
                        break;
                    default:
                        // popup, csp, removeparam, urlskip, header, replace, permissions, … zatím ne
                        return false;
                }
            }
            if (typesOn != 0) r.types = typesOn & ~typesOff;
            else if (typesOff != 0) r.types = ALL_TYPES & ~typesOff;
            if ((typesOn != 0 || typesOff != 0) && r.types == 0 && r.special == 0) return false;
        }
        if (badfilter) {
            badfilters.add(normalizeBad(r.raw, exception));
            return true;
        }
        if (pattern.isEmpty() || pattern.equals("*")) {
            // pravidla jen s volbami: musí mít aspoň doménu nebo to=, jinak by blokovala vše
            if (r.domIncl == null && r.toIncl == null && r.special == 0) return false;
            pattern = "*";
        }
        if (pattern.length() < 3 && !pattern.equals("*")) return false;
        r.pattern = r.matchCase ? pattern : pattern.toLowerCase(Locale.ROOT);
        r.raw = normalizeBad(r.raw, exception);
        netRules.add(r);
        return true;
    }

    private static String normalizeBad(String raw, boolean exception) {
        String s = raw.replaceAll("(?<=[$,])badfilter(,|$)", "").replaceAll("[$,]$", "");
        return (exception ? "@@" : "") + s;
    }

    private static List<String> splitOptions(String opts) {
        // čárky uvnitř regulárních výrazů v hodnotách (domain=/…/) neřešíme – taková pravidla padnou na domainList
        return Arrays.asList(opts.split(","));
    }

    /** "a.cz|~b.cz" → [[a.cz],[b.cz]]; null = nepodporované (regex domény). */
    private static String[][] domainList(String val, char sep) {
        if (val == null || val.isEmpty()) return null;
        List<String> in = new ArrayList<>();
        List<String> ex = new ArrayList<>();
        for (String d : val.toLowerCase(Locale.ROOT).split(sep == '|' ? "\\|" : ",")) {
            d = d.trim();
            if (d.isEmpty()) continue;
            if (d.startsWith("/")) return null;
            if (d.startsWith("~")) ex.add(d.substring(1));
            else in.add(d);
        }
        return new String[][]{in.isEmpty() ? null : in.toArray(new String[0]), ex.isEmpty() ? null : ex.toArray(new String[0])};
    }

    // ------------------------------------------------------------------ kosmetika

    /** Pozice oddělovače ##, #@#, #?#, #@?# – nebo -1. */
    private static int cosmeticSeparator(String l) {
        int i = l.indexOf('#');
        while (i >= 0 && i + 1 < l.length()) {
            char c = l.charAt(i + 1);
            if (c == '#' || c == '@' || c == '?') {
                // ochrana před URL s #fragmentem v síťovém pravidle: před ## nesmí být „/“ ani „$“
                if (i > 0) {
                    String before = l.substring(0, i);
                    if (before.contains("/") || before.contains("$") || before.contains("^") || before.contains("|")) return -1;
                }
                return i;
            }
            i = l.indexOf('#', i + 1);
        }
        return -1;
    }

    /** Procedurální operátory, které umí JS jádro ve stránce. */
    private static final String[] PROCEDURAL = {":has-text(", ":-abp-contains(", ":contains(", ":upward(", ":nth-ancestor(",
            ":matches-css(", ":matches-css-before(", ":matches-css-after(", ":min-text-length(", ":matches-path(",
            ":remove-attr(", ":remove-class("};
    /** Procedurální operátory, které zatím neumíme – takové pravidlo se přeskočí. */
    private static final String[] UNSUPPORTED = {":xpath(", ":watch-attr(", ":others(", ":shadow", ":if(", ":if-not(",
            ":matches-media(", ":matches-attr(", ":matches-prop(", ":spath(", ":-abp-properties("};
    /** Značka procedurálního pravidla v seznamech (aby se nepletlo s CSS). */
    static final char PROC = '\u0001';

    private boolean parseCosmetic(String l, int sep, boolean trusted) {
        String domains = l.substring(0, sep);
        String rest = l.substring(sep + 1);
        boolean exception = false;
        if (rest.startsWith("@")) {
            exception = true;
            rest = rest.substring(1);
        }
        if (rest.startsWith("?")) rest = rest.substring(1);   // #?# – procedurální, bere se jako ##
        if (!rest.startsWith("#")) return false;
        String body = rest.substring(1).trim();
        if (body.isEmpty() || body.startsWith("^") || body.startsWith("$")) return false;   // HTML filtry

        String[][] dl = domains.isEmpty() ? new String[][]{null, null} : domainList(domains, ',');
        if (dl == null) return false;
        String[] incl = dl[0];
        String[] excl = dl[1];

        // skriptlet
        if (body.startsWith("+js(") && body.endsWith(")")) {
            String argsJson = scriptletArgs(body.substring(4, body.length() - 1));
            if (argsJson == null) return false;
            CosRule r = new CosRule(argsJson, excl, exception, trusted);
            if (incl == null) {
                if (!exception) return false;      // obecné skriptlety uBO nepoužívá
                jsGenericExceptions.add(r);
                return true;
            }
            for (String d : incl) cosAdd(jsByHost, d, r);
            if (!exception && !argsJson.equals("[]")) usedScriptlets.add(firstArg(argsJson));
            return true;
        }

        // procedurální pravidlo (:has-text, :upward, :remove-attr …) – provede ho JS jádro ve stránce
        for (String u : UNSUPPORTED) if (body.contains(u)) return false;
        String proc = body.replace(":-abp-has(", ":has(");
        boolean isProc = false;
        for (String p : PROCEDURAL) if (proc.contains(p)) isProc = true;
        if (isProc) {
            if (proc.contains(":has(") && hasNestedProcedural(proc)) return false;
            if (proc.contains(":not(") && hasNestedProcedural(proc.substring(proc.indexOf(":not(")))) return false;
            if (incl == null && !exception) return false;      // obecná procedurální pravidla ne (drahá)
            String rule = PROC + proc;
            if (incl == null) {
                if (excl == null) genericUnhide.add(rule);
                return true;
            }
            CosRule r = new CosRule(rule, excl, exception, trusted);
            for (String d : incl) cosAdd(cosByHost, d, r);
            return true;
        }

        // CSS selektor
        String selector = body.replace(":-abp-has(", ":has(");
        String style = null;
        if (selector.endsWith(":remove()")) {
            selector = selector.substring(0, selector.length() - 9);
        } else {
            int st = selector.lastIndexOf(":style(");
            if (st > 0 && selector.endsWith(")")) {
                style = selector.substring(st + 7, selector.length() - 1);
                selector = selector.substring(0, st);
                if (style.contains("url(") || style.contains("{") || style.contains("}")) return false;
            }
        }
        if (selector.contains("{") || selector.contains("}")) return false;
        String rule = style == null ? selector : selector + "\u0000" + style;

        if (incl == null) {
            if (exception) {
                if (excl == null) {
                    genericUnhide.add(rule);
                    return true;
                }
                return false;
            }
            if (excl == null) genericHide.add(rule);
            else genericWithExcl.add(new CosRule(rule, excl, false, trusted));
            return true;
        }
        CosRule r = new CosRule(rule, excl, exception, trusted);
        for (String d : incl) cosAdd(cosByHost, d, r);
        return true;
    }

    /** Je uvnitř :has(…) / :not(…) procedurální operátor? (to CSS neumí a JS jádro taky ne) */
    private static boolean hasNestedProcedural(String s) {
        int i = s.indexOf(":has(");
        if (i < 0) i = s.indexOf(":not(");
        if (i < 0) return false;
        int depth = 0;
        for (int k = i; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == '(') depth++;
            else if (c == ')' && --depth == 0) {
                String inner = s.substring(i, k);
                for (String p : PROCEDURAL) if (inner.contains(p)) return true;
                return false;
            }
        }
        return false;
    }

    private static void cosAdd(Map<String, List<CosRule>> map, String host, CosRule r) {
        List<CosRule> l = map.get(host);
        if (l == null) map.put(host, l = new ArrayList<>(2));
        l.add(r);
    }

    /** Argumenty skriptletu „set-constant, a.b, true“ → JSON pole (čárky lze escapovat „\,“). */
    static String scriptletArgs(String s) {
        List<String> args = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean start = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (start && (c == ' ')) continue;
            if (start && (c == '"' || c == '\'' || c == '`')) {
                quote = c;
                start = false;
                continue;
            }
            start = false;
            if (quote != 0) {
                if (c == '\\' && i + 1 < s.length() && s.charAt(i + 1) == quote) {
                    cur.append(quote);
                    i++;
                } else if (c == quote) {
                    quote = 0;
                    // dočíst do čárky
                    while (i + 1 < s.length() && s.charAt(i + 1) != ',') i++;
                } else {
                    cur.append(c);
                }
                continue;
            }
            if (c == '\\' && i + 1 < s.length() && s.charAt(i + 1) == ',') {
                cur.append(',');
                i++;
            } else if (c == ',') {
                args.add(cur.toString().trim());
                cur.setLength(0);
                start = true;
            } else {
                cur.append(c);
            }
        }
        if (quote != 0) return null;
        String last = cur.toString().trim();
        if (!last.isEmpty() || !args.isEmpty()) args.add(last);
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) b.append(',');
            b.append(jsonString(args.get(i)));
        }
        return b.append(']').toString();
    }

    private static String firstArg(String json) {
        int e = json.indexOf("\",");
        String a = json.substring(2, e > 0 ? e : json.length() - 2);
        return a;
    }

    // ------------------------------------------------------------------ dokončení

    /** Po načtení všech seznamů: uplatní $badfilter a postaví index. */
    void finish() {
        for (NetRule r : netRules) {
            if (badfilters.contains(r.raw)) continue;
            if (r.exception && r.special != 0) {
                specialExceptions.add(r);
                if ((r.types == 0 && r.special != 0)) continue;   // čistě $document/$ghide výjimka
            }
            String token = bestToken(r.pattern);
            if (token == null) untokenized.add(r);
            else {
                List<NetRule> l = byToken.get(token);
                if (l == null) byToken.put(token, l = new ArrayList<>(1));
                l.add(r);
            }
        }
        netRules.clear();
        badfilters.clear();
    }

    /** Nejdelší celé alfanumerické slovo vzoru, které musí být v adrese i jako celé slovo. */
    private static String bestToken(String p) {
        if (p.startsWith("/") && p.endsWith("/") && p.length() > 2) return null;   // regex
        String best = null;
        int n = p.length();
        int i = 0;
        while (i < n) {
            if (!isTokenChar(p.charAt(i))) {
                i++;
                continue;
            }
            int s = i;
            while (i < n && isTokenChar(p.charAt(i))) i++;
            int e = i;
            // slovo musí být v adrese celé: nesmí sousedit s * ani končit na neukotveném kraji vzoru
            boolean leftOk = s > 0 && p.charAt(s - 1) != '*';
            boolean rightOk = e < n && p.charAt(e) != '*';
            if (leftOk && rightOk) {
                String t = p.substring(s, e).toLowerCase(Locale.ROOT);
                if (t.length() >= 2 && !COMMON.contains(t) && (best == null || t.length() > best.length())) best = t;
            }
        }
        return best;
    }

    /** Slova, která jsou skoro v každé adrese – špatný index. */
    private static final Set<String> COMMON = new HashSet<>(Arrays.asList("http", "https", "www", "com", "js", "html", "net", "org"));

    private static boolean isTokenChar(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '%';
    }

    // ------------------------------------------------------------------ dotaz: síť

    /** Výsledek pro požadavek. */
    static final class Verdict {
        final boolean block;
        final String redirect;

        Verdict(boolean block, String redirect) {
            this.block = block;
            this.redirect = redirect;
        }
    }

    static final Verdict ALLOW = new Verdict(false, null);

    /**
     * @param url      celá adresa požadavku
     * @param host     host požadavku
     * @param pageHost host stránky (null = neznámý)
     * @param type     typ zdroje (UNKNOWN, když nevíme)
     */
    Verdict match(String url, String host, String pageHost, int type, String method) {
        if (host == null) return ALLOW;
        if (pageHost != null && specialFor(pageHost, DOC) ) return ALLOW;
        String lower = url.toLowerCase(Locale.ROOT);
        boolean third = pageHost != null && !sameSite(host, pageHost);
        NetRule hit = null;
        boolean hitImportant = false;
        // kandidáti podle slov v adrese
        int n = lower.length();
        int i = 0;
        List<List<NetRule>> buckets = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        while (i < n) {
            if (!isTokenChar(lower.charAt(i))) {
                i++;
                continue;
            }
            int s = i;
            while (i < n && isTokenChar(lower.charAt(i))) i++;
            String t = lower.substring(s, i);
            if (!seen.add(t)) continue;
            List<NetRule> l = byToken.get(t);
            if (l != null) buckets.add(l);
        }
        buckets.add(untokenized);
        NetRule exc = null;
        for (List<NetRule> l : buckets) {
            for (NetRule r : l) {
                if (r.exception) continue;
                if (hitImportant) break;
                if (hit != null && !r.important) continue;
                if (applies(r, url, lower, host, pageHost, type, method, third)) {
                    hit = r;
                    if (r.important) hitImportant = true;
                }
            }
        }
        if (hit == null) return ALLOW;
        if (!hit.important) {
            for (List<NetRule> l : buckets) {
                for (NetRule r : l) {
                    if (!r.exception) continue;
                    if (applies(r, url, lower, host, pageHost, type, method, third)) {
                        exc = r;
                        break;
                    }
                }
                if (exc != null) break;
            }
            if (exc != null) return ALLOW;
        }
        return new Verdict(true, hit.redirect);
    }

    private static boolean applies(NetRule r, String url, String lower, String host, String pageHost, int type,
                                   String method, boolean third) {
        if (r.types != 0 && (r.types & type) == 0) return false;
        if (r.thirdParty == 1 && !third) return false;
        if (r.thirdParty == -1 && third) return false;
        if (r.method != null && method != null && !r.method.contains(method)) return false;
        if (r.domIncl != null || r.domExcl != null) {
            if (pageHost == null) return false;
            if (r.domExcl != null && anyHostMatch(r.domExcl, pageHost)) return false;
            if (r.domIncl != null && !anyHostMatch(r.domIncl, pageHost)) return false;
        }
        if (r.toIncl != null && !anyHostMatch(r.toIncl, host)) return false;
        if (r.toExcl != null && anyHostMatch(r.toExcl, host)) return false;
        if (r.denyallow != null && anyHostMatch(r.denyallow, host)) return false;
        return r.pattern.equals("*") || r.test(r.matchCase ? url : lower);
    }

    /** Má stránka výjimku $document / $generichide / …? */
    boolean specialFor(String pageHost, int flag) {
        Integer cached = specialCache.get(pageHost);
        if (cached == null) {
            int f = 0;
            for (int bit : new int[]{DOC, GENERICHIDE, ELEMHIDE, SPECIFICHIDE}) if (computeSpecial(pageHost, bit)) f |= bit;
            if (specialCache.size() > 500) specialCache.clear();
            specialCache.put(pageHost, cached = f);
        }
        return (cached & flag) != 0;
    }

    private final java.util.concurrent.ConcurrentHashMap<String, Integer> specialCache = new java.util.concurrent.ConcurrentHashMap<>();

    private boolean computeSpecial(String pageHost, int flag) {
        String url = "https://" + pageHost + "/";
        for (NetRule r : specialExceptions) {
            if ((r.special & flag) == 0) continue;
            if (r.domIncl != null && !anyHostMatch(r.domIncl, pageHost)) continue;
            if (r.domExcl != null && anyHostMatch(r.domExcl, pageHost)) continue;
            if (r.pattern.equals("*") || r.test(url)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ dotaz: kosmetika a skriptlety

    /** Obecná skrývací pravidla (bez :style) – vkládají se na každou stránku, kde nejsou vypnutá. */
    List<String> genericSelectors() {
        List<String> out = new ArrayList<>(genericHide.size());
        for (String s : genericHide) {
            if (s.indexOf('\u0000') >= 0 || genericUnhide.contains(s)) continue;
            out.add(s);
        }
        return out;
    }

    /**
     * Pravidla pro konkrétní web: [0] selektory ke skrytí, [1] páry selektor + styl,
     * [2] obecné selektory, které se na webu skrývat nemají (#@#).
     */
    List<String>[] cosmeticForSpecific(String host) {
        @SuppressWarnings("unchecked")
        List<String>[] out = new List[]{new ArrayList<String>(), new ArrayList<String>(), new ArrayList<String>(), new ArrayList<String>()};
        if (host == null || specialFor(host, ELEMHIDE)) return out;
        boolean generic = !specialFor(host, GENERICHIDE);
        Set<String> hide = new LinkedHashSet<>();
        Set<String> unhide = new HashSet<>();
        if (!specialFor(host, SPECIFICHIDE)) {
            for (List<CosRule> l : rulesForHost(cosByHost, host)) {
                for (CosRule r : l) {
                    if (r.excl != null && anyHostMatch(r.excl, host)) continue;
                    if (r.exception) unhide.add(r.selector);
                    else hide.add(r.selector);
                }
            }
        }
        if (generic) {
            for (CosRule r : genericWithExcl) if (!anyHostMatch(r.excl, host)) hide.add(r.selector);
            for (String s : genericHide) if (s.indexOf('\u0000') >= 0) hide.add(s);
        }
        for (String s : hide) {
            if (unhide.contains(s) || genericUnhide.contains(s)) continue;
            if (s.charAt(0) == PROC) {
                out[3].add(s.substring(1));
                continue;
            }
            int z = s.indexOf('\u0000');
            if (z < 0) out[0].add(s);
            else {
                out[1].add(s.substring(0, z));
                out[1].add(s.substring(z + 1));
            }
        }
        for (String s : unhide) if (s.indexOf('\u0000') < 0 && genericHide.contains(s)) out[2].add(s);
        return out;
    }

    /** Skriptlety pro stránku jako seznam JSON polí argumentů. */
    List<String> scriptletsFor(String host) {
        List<String> out = new ArrayList<>();
        if (host == null) return out;
        Set<String> off = new HashSet<>();
        boolean allOff = false;
        List<CosRule> calls = new ArrayList<>();
        for (CosRule r : jsGenericExceptions) {
            if (r.excl != null && anyHostMatch(r.excl, host)) continue;
            if (r.selector.equals("[]")) allOff = true;
            else off.add(r.selector);
        }
        for (List<CosRule> l : rulesForHost(jsByHost, host)) {
            for (CosRule r : l) {
                if (r.excl != null && anyHostMatch(r.excl, host)) continue;
                if (r.exception) {
                    if (r.selector.equals("[]")) allOff = true;
                    else off.add(r.selector);
                } else {
                    calls.add(r);
                }
            }
        }
        if (allOff) return out;
        Set<String> done = new HashSet<>();
        for (CosRule r : calls) {
            if (off.contains(r.selector) || !done.add(r.selector)) continue;
            if (!r.trusted && firstArg(r.selector).startsWith("trusted-")) continue;
            out.add(r.selector);
        }
        return out;
    }

    /** Pravidla pro host a všechny nadřazené domény, plus entity „example.*“. */
    private static List<List<CosRule>> rulesForHost(Map<String, List<CosRule>> map, String host) {
        List<List<CosRule>> out = new ArrayList<>();
        String h = host;
        while (true) {
            List<CosRule> l = map.get(h);
            if (l != null) out.add(l);
            // entita: „example.*“ pro example.cz, example.co.uk …
            int dot = h.indexOf('.');
            if (dot > 0) {
                List<CosRule> e = map.get(h.substring(0, dot) + ".*");
                if (e != null && isEntityOf(h.substring(dot + 1))) out.add(e);
            }
            if (dot < 0) break;
            h = h.substring(dot + 1);
        }
        return out;
    }

    /** Je zbytek za názvem jen veřejná přípona (cz, com, co.uk …)? */
    private static boolean isEntityOf(String suffix) {
        return !suffix.contains(".") || MULTI_SUFFIX.contains(suffix);
    }

    // ------------------------------------------------------------------ pomocníci

    static boolean anyHostMatch(String[] list, String host) {
        for (String d : list) {
            if (d.endsWith(".*")) {
                String name = d.substring(0, d.length() - 2);
                String h = host;
                while (true) {
                    if (h.startsWith(name + ".") && isEntityOf(h.substring(name.length() + 1))) return true;
                    int dot = h.indexOf('.');
                    if (dot < 0) break;
                    h = h.substring(dot + 1);
                }
            } else if (host.equals(d) || host.endsWith("." + d)) {
                return true;
            }
        }
        return false;
    }

    private static final Set<String> MULTI_SUFFIX = new HashSet<>(Arrays.asList(
            "co.uk", "org.uk", "ac.uk", "gov.uk", "com.au", "net.au", "org.au", "co.nz", "co.jp", "ne.jp", "or.jp",
            "com.br", "com.mx", "com.ar", "com.tr", "com.cn", "com.hk", "com.tw", "co.kr", "co.in", "co.za", "com.sg",
            "com.my", "com.ua", "com.pl", "co.il", "com.vn", "com.ph", "com.pk", "com.eg", "com.sa", "co.id"));

    /** Hlavní doména (eTLD+1, zjednodušeně). */
    static String baseDomain(String h) {
        int last = h.lastIndexOf('.');
        if (last <= 0) return h;
        int prev = h.lastIndexOf('.', last - 1);
        if (prev < 0) return h;
        if (MULTI_SUFFIX.contains(h.substring(prev + 1))) {
            int prev2 = h.lastIndexOf('.', prev - 1);
            return prev2 < 0 ? h : h.substring(prev2 + 1);
        }
        return h.substring(prev + 1);
    }

    static boolean sameSite(String a, String b) {
        return baseDomain(a).equals(baseDomain(b));
    }

    private static boolean isHostname(String s) {
        if (s.isEmpty() || s.length() > 253) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '.' || c == '-' || c == '_')) {
                return false;
            }
        }
        return !s.startsWith(".") && !s.endsWith(".");
    }

    /** Vzor ABP → regulární výraz. */
    static Pattern toRegex(String p, boolean matchCase) {
        int flags = matchCase ? 0 : Pattern.CASE_INSENSITIVE;
        if (p.length() > 2 && p.startsWith("/") && p.endsWith("/")) {
            return Pattern.compile(p.substring(1, p.length() - 1), flags);
        }
        StringBuilder re = new StringBuilder();
        int i = 0;
        int end = p.length();
        if (p.startsWith("||")) {
            re.append("^[a-z][a-z0-9+.-]*:(?://)?(?:[^/?#]*\\.)?");
            i = 2;
        } else if (p.startsWith("|")) {
            re.append('^');
            i = 1;
        }
        boolean anchorEnd = end > i && p.charAt(end - 1) == '|';
        if (anchorEnd) end--;
        for (; i < end; i++) {
            char c = p.charAt(i);
            switch (c) {
                case '*':
                    re.append(".*");
                    break;
                case '^':
                    re.append("(?:[^\\w.%\\-]|$)");
                    break;
                default:
                    if ("\\.+?()[]{}$|".indexOf(c) >= 0) re.append('\\');
                    re.append(c);
            }
        }
        if (anchorEnd) re.append('$');
        return Pattern.compile(re.toString(), flags);
    }

    static String jsonString(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    b.append("\\\"");
                    break;
                case '\\':
                    b.append("\\\\");
                    break;
                case '\n':
                    b.append("\\n");
                    break;
                case '\r':
                    b.append("\\r");
                    break;
                case '\t':
                    b.append("\\t");
                    break;
                default:
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
