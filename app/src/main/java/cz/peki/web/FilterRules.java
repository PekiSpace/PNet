package cz.peki.web;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Pravidla blokování sestavená z filtrů. Zatím umí doménová pravidla:
 * <ul>
 *   <li>Adblock syntaxe {@code ||domena.cz^} (i s volbami {@code $third-party} a typy zdrojů),</li>
 *   <li>výjimky {@code @@||domena.cz^} a vypnutí na celém webu {@code @@||web.cz^$document},</li>
 *   <li>hosts soubory ({@code 0.0.0.0 domena.cz}) a holé seznamy domén.</li>
 * </ul>
 * Kosmetická pravidla ({@code ##}) a vzory v cestě se zatím přeskakují.
 */
final class FilterRules {
    final Set<String> block = new HashSet<>();
    final Set<String> blockThirdParty = new HashSet<>();
    final Set<String> allow = new HashSet<>();
    final Set<String> allowSite = new HashSet<>();

    static final FilterRules EMPTY = new FilterRules();

    private static final Set<String> TYPES = new HashSet<>(java.util.Arrays.asList(
            "script", "image", "stylesheet", "xmlhttprequest", "subdocument", "media", "font", "object",
            "ping", "websocket", "other", "important", "all", "1p", "first-party", "3p"));

    int size() {
        return block.size() + blockThirdParty.size() + allow.size() + allowSite.size();
    }

    /** Přidá pravidla z jednoho seznamu, vrátí počet přidaných. */
    int add(Reader in) throws IOException {
        int n = 0;
        BufferedReader r = new BufferedReader(in);
        String line;
        while ((line = r.readLine()) != null) {
            if (parse(line.trim())) n++;
        }
        return n;
    }

    private boolean parse(String l) {
        if (l.isEmpty() || l.startsWith("!") || l.startsWith("[") || l.startsWith("#")) return false;
        if (l.contains("##") || l.contains("#@#") || l.contains("#?#") || l.contains("#$#") || l.contains("#%#")) return false;

        // hosts soubor
        if (l.startsWith("0.0.0.0 ") || l.startsWith("127.0.0.1 ") || l.startsWith("::1 ")) {
            String d = l.substring(l.indexOf(' ') + 1).trim();
            int hash = d.indexOf('#');
            if (hash >= 0) d = d.substring(0, hash).trim();
            if (d.contains(" ") || d.equals("localhost") || !isDomain(d)) return false;
            return block.add(d.toLowerCase(Locale.ROOT));
        }

        boolean exception = l.startsWith("@@");
        if (exception) l = l.substring(2);

        if (!l.startsWith("||")) {
            // holá doména na řádku (domain lists)
            if (!exception && isDomain(l) && l.indexOf('.') > 0) return block.add(l.toLowerCase(Locale.ROOT));
            return false;
        }

        String opts = "";
        int dollar = l.indexOf('$');
        if (dollar >= 0) {
            opts = l.substring(dollar + 1);
            l = l.substring(0, dollar);
        }
        // ||domena.cz^ nebo ||domena.cz/ … jen celé domény
        String body = l.substring(2);
        if (body.endsWith("^|")) body = body.substring(0, body.length() - 2);
        else if (body.endsWith("^") || body.endsWith("/")) body = body.substring(0, body.length() - 1);
        if (!isDomain(body)) return false;
        String domain = body.toLowerCase(Locale.ROOT);

        boolean thirdParty = false;
        boolean document = false;
        if (!opts.isEmpty()) {
            for (String o : opts.split(",")) {
                o = o.trim();
                if (o.equals("third-party") || o.equals("3p")) thirdParty = true;
                else if (o.equals("document") || o.equals("doc")) document = true;
                else if (o.startsWith("~") && TYPES.contains(o.substring(1))) continue;
                else if (o.equals("~third-party") || o.equals("first-party") || o.equals("1p")) return false;
                else if (!TYPES.contains(o)) return false;   // domain=, csp=, redirect= … zatím ne
            }
        }

        if (exception) {
            return document ? allowSite.add(domain) : allow.add(domain);
        }
        if (document) return false;
        return thirdParty ? blockThirdParty.add(domain) : block.add(domain);
    }

    /**
     * Má se požadavek na {@code host} zablokovat, když je otevřená stránka {@code pageHost}?
     */
    boolean blocks(String host, String pageHost) {
        if (host == null) return false;
        if (pageHost != null && matches(allowSite, pageHost)) return false;
        if (matches(allow, host)) return false;
        if (matches(block, host)) return true;
        return pageHost != null && !sameSite(host, pageHost) && matches(blockThirdParty, host);
    }

    /** Shoda domény nebo některé nadřazené (a.b.reklama.cz → reklama.cz). */
    static boolean matches(Set<String> set, String host) {
        if (set.isEmpty()) return false;
        String h = host;
        while (true) {
            if (set.contains(h)) return true;
            int dot = h.indexOf('.');
            if (dot < 0) return false;
            h = h.substring(dot + 1);
        }
    }

    /** Hrubé určení „stejného webu“: shodují se poslední dvě části domény. */
    static boolean sameSite(String a, String b) {
        return base(a).equals(base(b));
    }

    private static String base(String h) {
        int last = h.lastIndexOf('.');
        if (last <= 0) return h;
        int prev = h.lastIndexOf('.', last - 1);
        return prev < 0 ? h : h.substring(prev + 1);
    }

    private static boolean isDomain(String s) {
        if (s.isEmpty() || s.length() > 253) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '.' || c == '-' || c == '_')) {
                return false;
            }
        }
        return !s.startsWith(".") && !s.endsWith(".");
    }
}
