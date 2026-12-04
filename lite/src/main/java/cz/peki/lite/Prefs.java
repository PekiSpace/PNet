package cz.peki.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

/** Nastavení PNet Lite. */
final class Prefs {
    static final String SEARCH = "search";
    static final String BAR_MODE = "bar_mode";      // fixed / auto
    static final String ADBLOCK = "adblock";
    static final String XADS = "xads";
    static final String JS = "js";
    static final String HISTORY = "history";
    static final String THIRD_COOKIES = "third_cookies";
    static final String TEXT_ZOOM = "text_zoom";
    static final String DARK = "dark";
    static final String RESTORE = "restore_tabs";
    static final String PULL = "pull_refresh";
    static final String PW_SAVE = "pw_save";        // nabízet uložení hesel
    static final String PW_LOCK = "pw_lock";        // hesla zamčená otiskem / zámkem obrazovky

    /** klíč, název, adresa hledání (%s = dotaz) */
    static final String[][] ENGINES = {
            {"ddg", "DuckDuckGo", "https://duckduckgo.com/?q=%s"},
            {"google", "Google", "https://www.google.com/search?q=%s"},
            {"seznam", "Seznam", "https://search.seznam.cz/?q=%s"},
            {"startpage", "Startpage", "https://www.startpage.com/do/search?q=%s"},
            {"brave", "Brave", "https://search.brave.com/search?q=%s"},
    };

    private Prefs() {
    }

    static SharedPreferences of(Context c) {
        return c.getSharedPreferences("lite", Context.MODE_PRIVATE);
    }

    static String searchKey(Context c) {
        return of(c).getString(SEARCH, "ddg");
    }

    static String searchUrl(Context c, String q) {
        String key = searchKey(c);
        for (String[] e : ENGINES) if (e[0].equals(key)) return e[2].replace("%s", Uri.encode(q));
        return ENGINES[0][2].replace("%s", Uri.encode(q));
    }

    static String barMode(Context c) {
        return "fixed".equals(of(c).getString(BAR_MODE, "auto")) ? "fixed" : "auto";
    }

    static boolean adblock(Context c) {
        return of(c).getBoolean(ADBLOCK, true);
    }

    static boolean xads(Context c) {
        return of(c).getBoolean(XADS, true);
    }

    static boolean js(Context c) {
        return of(c).getBoolean(JS, true);
    }

    static boolean history(Context c) {
        return of(c).getBoolean(HISTORY, true);
    }

    static boolean thirdCookies(Context c) {
        return of(c).getBoolean(THIRD_COOKIES, false);
    }

    static boolean restoreTabs(Context c) {
        return of(c).getBoolean(RESTORE, true);
    }

    static boolean pullRefresh(Context c) {
        return of(c).getBoolean(PULL, true);
    }

    static boolean pwSave(Context c) {
        return of(c).getBoolean(PW_SAVE, true);
    }

    static boolean dark(Context c) {
        return of(c).getBoolean(DARK, false);
    }

    static int textZoom(Context c) {
        return of(c).getInt(TEXT_ZOOM, 100);
    }
}
