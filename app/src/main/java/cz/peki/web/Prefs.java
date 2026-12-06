package cz.peki.web;

import android.content.Context;
import android.content.SharedPreferences;

/** Nastavení prohlížeče (jen v telefonu). */
final class Prefs {
    static final String SEARCH = "search";
    static final String SUGGEST = "suggest";
    static final String HISTORY = "history";
    static final String THIRD_PARTY_COOKIES = "third_party_cookies";
    static final String JAVASCRIPT = "javascript";
    static final String POPUPS = "popups";
    static final String TEXT_ZOOM = "text_zoom";
    static final String HIDE_BAR = "hide_bar";
    static final String BAR_MODE = "bar_mode";   // fixed / auto
    static final String SWIPE_TABS = "swipe_tabs";
    static final String DESKTOP = "desktop";
    static final String RESTORE_TABS = "restore_tabs";
    static final String AUTOFILL = "autofill";
    static final String HTTPS_ONLY = "https_only";
    static final String BG_AUDIO = "bg_audio";
    static final String EDGE_SWIPE = "edge_swipe";
    static final String PULL_REFRESH = "pull_refresh";
    static final String ADBLOCK = "adblock";        // vestavěné blokování reklam (filtry jako v PNet Lite)
    static final String PW_SAVE = "pw_save";        // nabízet uložení hesel
    static final String PW_LOCK = "pw_lock";        // hesla zamčená otiskem / zámkem obrazovky

    /** Vyhledávače: klíč, název, adresa (dotaz se přidá na konec). */
    static final String[][] ENGINES = {
            {"ddg", "DuckDuckGo", "https://duckduckgo.com/?q="},
            {"startpage", "Startpage", "https://www.startpage.com/do/search?query="},
            {"brave", "Brave", "https://search.brave.com/search?q="},
            {"seznam", "Seznam", "https://search.seznam.cz/?q="},
            {"qwant", "Qwant", "https://www.qwant.com/?q="},
            {"ecosia", "Ecosia", "https://www.ecosia.org/search?q="},
            {"bing", "Bing", "https://www.bing.com/search?q="},
    };

    private Prefs() {
    }

    static SharedPreferences of(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static String searchKey(Context c) {
        return of(c).getString(SEARCH, "ddg");
    }

    static String searchUrl(Context c) {
        String k = searchKey(c);
        for (String[] e : ENGINES) if (e[0].equals(k)) return e[2];
        return ENGINES[0][2];
    }

    static boolean suggest(Context c) {
        return of(c).getBoolean(SUGGEST, true);
    }

    static boolean history(Context c) {
        return of(c).getBoolean(HISTORY, true);
    }

    static boolean thirdPartyCookies(Context c) {
        return of(c).getBoolean(THIRD_PARTY_COOKIES, false);
    }

    static boolean javascript(Context c) {
        return of(c).getBoolean(JAVASCRIPT, true);
    }

    static boolean popups(Context c) {
        return of(c).getBoolean(POPUPS, false);
    }

    static int textZoom(Context c) {
        return of(c).getInt(TEXT_ZOOM, 100);
    }

    /** Spodní lišta: fixed = pořád vidět, auto = zajíždí při rolování dolů (dřívější „Tlačítkem“ = auto). */
    static String barMode(Context c) {
        String m = of(c).getString(BAR_MODE, null);
        if (m != null) return "fixed".equals(m) ? "fixed" : "auto";
        return of(c).getBoolean(HIDE_BAR, true) ? "auto" : "fixed";
    }

    static boolean swipeTabs(Context c) {
        return of(c).getBoolean(SWIPE_TABS, true);
    }

    static boolean desktop(Context c) {
        return of(c).getBoolean(DESKTOP, false);
    }

    static boolean adblock(Context c) {
        return of(c).getBoolean(ADBLOCK, true);
    }

    static boolean pwSave(Context c) {
        return of(c).getBoolean(PW_SAVE, true);
    }

    static boolean autofill(Context c) {
        return of(c).getBoolean(AUTOFILL, true);
    }

    static boolean httpsOnly(Context c) {
        return of(c).getBoolean(HTTPS_ONLY, true);
    }

    static boolean bgAudio(Context c) {
        return of(c).getBoolean(BG_AUDIO, false);
    }

    static boolean edgeSwipe(Context c) {
        return of(c).getBoolean(EDGE_SWIPE, true);
    }

    // oprávnění webů: „host|camera“ → true/false
    static android.content.SharedPreferences perms(Context c) {
        return c.getSharedPreferences("perms", Context.MODE_PRIVATE);
    }

    static boolean pullRefresh(Context c) {
        return of(c).getBoolean(PULL_REFRESH, true);
    }

    /** Velikost písma pro konkrétní web (nebo výchozí). */
    static int zoomFor(Context c, String host) {
        int def = textZoom(c);
        if (host == null) return def;
        return c.getSharedPreferences("zoom", Context.MODE_PRIVATE).getInt(stripWww(host), def);
    }

    static void setZoomFor(Context c, String host, int zoom) {
        if (host == null) return;
        android.content.SharedPreferences z = c.getSharedPreferences("zoom", Context.MODE_PRIVATE);
        if (zoom == textZoom(c)) z.edit().remove(stripWww(host)).apply();
        else z.edit().putInt(stripWww(host), zoom).apply();
    }

    private static String stripWww(String h) {
        return h.startsWith("www.") ? h.substring(4) : h;
    }

    static boolean restoreTabs(Context c) {
        return of(c).getBoolean(RESTORE_TABS, true);
    }

    // ------------------------------------------------------------------ schované prvky (podle webu)

    static android.content.SharedPreferences hidden(Context c) {
        return c.getSharedPreferences("hidden", Context.MODE_PRIVATE);
    }

    /** Selektory CSS schovaných prvků pro web. */
    static java.util.List<String> hiddenFor(Context c, String host) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (host == null) return out;
        try {
            org.json.JSONArray a = new org.json.JSONArray(hidden(c).getString(stripWww(host), "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) {
        }
        return out;
    }

    static void addHidden(Context c, String host, String selector) {
        if (host == null || selector == null || selector.isEmpty()) return;
        java.util.List<String> l = hiddenFor(c, host);
        if (l.contains(selector)) return;
        l.add(selector);
        hidden(c).edit().putString(stripWww(host), new org.json.JSONArray(l).toString()).apply();
    }
}
