package cz.peki.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.CookieManager;

import java.util.ArrayList;
import java.util.List;

/** Nastavení jednotlivých webů: písmo, verze pro počítač, blokování reklam, schované prvky. */
final class Sites {
    private Sites() {
    }

    private static SharedPreferences p(Context c) {
        return Prefs.of(c);
    }

    /** Velikost písma pro web (nebo globální). */
    static int zoom(Context c, String host) {
        int z = host == null ? 0 : p(c).getInt("site:" + host + ":zoom", 0);
        return z > 0 ? z : Prefs.textZoom(c);
    }

    static void setZoom(Context c, String host, int z) {
        if (z <= 0) p(c).edit().remove("site:" + host + ":zoom").apply();
        else p(c).edit().putInt("site:" + host + ":zoom", z).apply();
    }

    static boolean desktop(Context c, String host) {
        return p(c).getBoolean("site:" + host + ":desktop", false);
    }

    static void setDesktop(Context c, String host, boolean v) {
        p(c).edit().putBoolean("site:" + host + ":desktop", v).apply();
    }

    static boolean noBlock(Context c, String host) {
        return p(c).getBoolean("site:" + host + ":noblock", false);
    }

    static void setNoBlock(Context c, String host, boolean v) {
        p(c).edit().putBoolean("site:" + host + ":noblock", v).apply();
    }

    /** Domény, které se na webu nikdy neblokují (povolené z diagnostiky blokování). */
    static List<String> allowed(Context c, String host) {
        List<String> out = new ArrayList<>();
        String s = p(c).getString("site:" + host + ":allow", "");
        for (String line : s.split("\n")) if (!line.trim().isEmpty()) out.add(line.trim());
        return out;
    }

    static void setAllowed(Context c, String host, String domain, boolean on) {
        List<String> l = allowed(c, host);
        l.remove(domain);
        if (on) l.add(domain);
        if (l.isEmpty()) p(c).edit().remove("site:" + host + ":allow").apply();
        else p(c).edit().putString("site:" + host + ":allow", String.join("\n", l)).apply();
    }

    /** Je požadavek na doménu (nebo její subdoménu) na tomhle webu povolený? */
    static boolean isAllowed(Context c, String pageHost, String reqHost) {
        String s = p(c).getString("site:" + pageHost + ":allow", "");
        if (s.isEmpty() || reqHost == null) return false;
        for (String d : s.split("\n")) {
            d = d.trim();
            if (d.isEmpty()) continue;
            if (reqHost.equals(d) || reqHost.endsWith("." + d)) return true;
        }
        return false;
    }

    static List<String> hidden(Context c, String host) {
        List<String> out = new ArrayList<>();
        String s = p(c).getString("site:" + host + ":hide", "");
        for (String line : s.split("\n")) if (!line.trim().isEmpty()) out.add(line.trim());
        return out;
    }

    static void addHidden(Context c, String host, String selector) {
        List<String> l = hidden(c, host);
        if (l.contains(selector)) return;
        l.add(selector);
        p(c).edit().putString("site:" + host + ":hide", String.join("\n", l)).apply();
    }

    static void removeHidden(Context c, String host, String selector) {
        List<String> l = hidden(c, host);
        l.remove(selector);
        if (l.isEmpty()) clearHidden(c, host);
        else p(c).edit().putString("site:" + host + ":hide", String.join("\n", l)).apply();
    }

    /**
     * Jednorázově: pryč krátká pravidla (jeden prvek, jen obecné třídy) – byla jedinečná jen v době
     * výběru a později chytala i jiné prvky (např. všechny galerie fotek).
     */
    static void repairHidden(Context c) {
        if (p(c).getBoolean("hide_repaired_1", false)) return;
        for (String host : hiddenHosts(c)) {
            for (String sel : hidden(c, host)) {
                if (!sel.contains(">") && !sel.startsWith("#")) removeHidden(c, host, sel);
            }
        }
        p(c).edit().putBoolean("hide_repaired_1", true).apply();
    }

    static void clearHidden(Context c, String host) {
        p(c).edit().remove("site:" + host + ":hide").apply();
    }

    /** Všechny weby se schovanými prvky (pro nastavení). */
    static List<String> hiddenHosts(Context c) {
        List<String> out = new ArrayList<>();
        for (String k : p(c).getAll().keySet()) {
            if (k.startsWith("site:") && k.endsWith(":hide")) out.add(k.substring(5, k.length() - 5));
        }
        java.util.Collections.sort(out);
        return out;
    }

    static String hiddenCss(Context c, String host) {
        StringBuilder b = new StringBuilder();
        for (String sel : hidden(c, host)) b.append(sel).append("{display:none!important}\n");
        return b.toString();
    }

    /** Smaže cookies jednoho webu (WebView neumí mazat po webech – přepíšou se jako prošlé). */
    static void clearCookies(String url) {
        CookieManager cm = CookieManager.getInstance();
        String all = cm.getCookie(url);
        if (all == null) return;
        String host = android.net.Uri.parse(url).getHost();
        for (String part : all.split(";")) {
            String name = part.split("=", 2)[0].trim();
            if (name.isEmpty()) continue;
            String gone = name + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT";
            cm.setCookie(url, gone + "; Path=/");
            if (host != null) {
                cm.setCookie(url, gone + "; Path=/; Domain=" + host);
                int dot = host.indexOf('.');
                if (dot > 0 && host.indexOf('.', dot + 1) > 0) cm.setCookie(url, gone + "; Path=/; Domain=" + host.substring(dot));
            }
        }
        cm.flush();
    }
}
