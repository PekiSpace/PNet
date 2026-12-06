package cz.peki.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Ovládací panel pro X – nastavení (jen v telefonu) a jejich předání skriptu xpanel.js. */
final class XPanel {
    static final Set<String> ORIGINS = new HashSet<>(Arrays.asList(
            "https://x.com", "https://*.x.com", "https://twitter.com", "https://*.twitter.com"));

    static final String ENABLED = "enabled";
    static final String MUTED = "mutedWords";
    static final String CSS = "customCss";

    /** Přepínač: klíč, popis, výchozí hodnota. Oddíl začíná řádkem {null, název}. */
    static final Object[][] TOGGLES = {
            {null, "Časová osa"},
            {"defaultFollowing", "Otevírat kartu Sledované místo Pro vás", true},
            {"hideAds", "Schovat reklamy (sponzorované příspěvky)", true},
            {"hideSuggested", "Schovat doporučení (Koho sledovat, Témata, Komunity, Objevit další)", true},
            {"hideRetweets", "Schovat reposty", false},
            {"hideQuotes", "Schovat citace (příspěvky citující jiný příspěvek)", false},
            {null, "Odpovědi"},
            {"hidePremiumReplies", "Schovat odpovědi s modrou fajfkou od lidí, které nesleduješ", false},
            {null, "Příspěvky"},
            {"unblur", "Nerozmazávat citlivý obsah", false},
            {"cleanLinks", "Kopírovat a sdílet odkazy bez sledovacích parametrů", true},
            {"hideViews", "Schovat počet zobrazení", true},
            {"hideMetrics", "Schovat počty odpovědí, repostů, lajků a záložek", false},
            {"hideProfileMetrics", "Schovat počty sledujících na profilu", false},
            {"reducedInteraction", "Jen čtení – bez lišty akcí pod příspěvky", false},
            {"hideShare", "Schovat tlačítko Sdílet", false},
            {"hideBookmark", "Schovat tlačítko Záložky", false},
            {null, "Navigace a nabídky"},
            {"hideGrok", "Schovat Grok", true},
            {"hidePremium", "Schovat nabídky Premium a ověření", true},
            {"hideBusiness", "Schovat Práci, Monetizaci a reklamní nabídky", true},
            {"hideCommunities", "Schovat Komunity", false},
            {"hideCompose", "Schovat plovoucí tlačítko Napsat", false},
            {null, "Vzhled"},
            {"noChirp", "Systémové písmo místo písma X (Chirp)", false},
    };

    private XPanel() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("xpanel", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean(ENABLED, true);
    }

    static void setEnabled(Context c, boolean v) {
        prefs(c).edit().putBoolean(ENABLED, v).apply();
    }

    static boolean get(Context c, String key) {
        for (Object[] t : TOGGLES) if (key.equals(t[0])) return prefs(c).getBoolean(key, (Boolean) t[2]);
        return false;
    }

    static void set(Context c, String key, boolean v) {
        prefs(c).edit().putBoolean(key, v).apply();
    }

    static String text(Context c, String key) {
        return prefs(c).getString(key, "");
    }

    static void setText(Context c, String key, String v) {
        prefs(c).edit().putString(key, v == null ? "" : v).apply();
    }

    /** Výchozí hodnoty všeho kromě zapnutí panelu. */
    static void reset(Context c) {
        boolean on = enabled(c);
        prefs(c).edit().clear().putBoolean(ENABLED, on).apply();
    }

    /** Nastavení jako JSON pro skript (null = panel vypnutý). */
    static String config(Context c) {
        if (!enabled(c)) return null;
        try {
            JSONObject o = new JSONObject();
            o.put("enabled", true);
            for (Object[] t : TOGGLES) if (t[0] != null) o.put((String) t[0], get(c, (String) t[0]));
            o.put(MUTED, text(c, MUTED));
            o.put(CSS, text(c, CSS));
            return o.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Skript na začátek stránek X: nastavení + xpanel.js. */
    static String script(String config, String body) {
        return "window.__pnx=" + config + ";\n" + body;
    }

    static boolean isX(String url) {
        try {
            String h = url == null ? null : Uri.parse(url).getHost();
            return h != null && (h.equals("x.com") || h.endsWith(".x.com") || h.equals("twitter.com") || h.endsWith(".twitter.com"));
        } catch (Exception e) {
            return false;
        }
    }
}
