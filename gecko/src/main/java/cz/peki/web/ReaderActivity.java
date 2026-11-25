package cz.peki.web;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;

/**
 * Režim čtečky: článek vytažený Readability (Mozilla, Apache 2.0) jako čistý text.
 * Písmo, velikost a barvy se nastavují tady; odkazy se otevřou v prohlížeči.
 */
public class ReaderActivity extends Activity {
    /** Výsledek Readability z prohlížeče (moc velký do Intentu). */
    static JSONObject article;
    static String pageUrl;
    static final String EXTRA_URL = "url";

    private GeckoView web;
    private GeckoSession session;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (article == null) {
            finish();
            return;
        }
        prefs = getSharedPreferences("reader", MODE_PRIVATE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.addView(Ui.iconButton(this, "✕", v -> finish()));
        TextView site = Ui.line(this, BrowserActivity.displayUrl(android.net.Uri.parse(pageUrl).getHost()), 15, Ui.TEXT_DIM);
        site.setPadding(dp(8), 0, 0, 0);
        bar.addView(site, new LinearLayout.LayoutParams(0, -2, 1f));
        bar.addView(button("A−", v -> size(-10)));
        bar.addView(button("A+", v -> size(10)));
        bar.addView(button("Aa", v -> {
            prefs.edit().putBoolean("serif", !prefs.getBoolean("serif", true)).apply();
            render();
        }));
        bar.addView(button("◐", v -> {
            String[] themes = {"dark", "black", "sepia", "light"};
            String cur = prefs.getString("theme", "dark");
            int i = 0;
            for (int k = 0; k < themes.length; k++) if (themes[k].equals(cur)) i = k;
            prefs.edit().putString("theme", themes[(i + 1) % themes.length]).apply();
            render();
        }));
        root.addView(bar);

        // článek bez JavaScriptu; odkazy se otevřou v prohlížeči
        session = new GeckoSession(new GeckoSessionSettings.Builder().allowJavascript(false).build());
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s, GeckoSession.NavigationDelegate.LoadRequest req) {
                if (req.uri.startsWith("data:") || req.uri.startsWith("about:")) return GeckoResult.fromValue(AllowOrDeny.ALLOW);
                setResult(RESULT_OK, new Intent().putExtra(EXTRA_URL, req.uri));
                finish();
                return GeckoResult.fromValue(AllowOrDeny.DENY);
            }
        });
        session.open(Gecko.runtime(this));
        web = new GeckoView(this);
        web.setSession(session);
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        Ui.edgeToEdge(this, root);
        render();
    }

    private TextView button(String label, android.view.View.OnClickListener l) {
        TextView t = Ui.iconButton(this, label, l);
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private void size(int d) {
        int s = Math.max(70, Math.min(200, prefs.getInt("size", 110) + d));
        prefs.edit().putInt("size", s).apply();
        render();
    }

    private void render() {
        String theme = prefs.getString("theme", "dark");
        String bg, fg, link, dim;
        switch (theme) {
            case "black":
                bg = "#000000"; fg = "#E6E6E6"; link = "#7DB0FF"; dim = "#8E9099";
                break;
            case "sepia":
                bg = "#F4ECD8"; fg = "#3B2F1E"; link = "#8A4B0F"; dim = "#7A6A55";
                break;
            case "light":
                bg = "#FFFFFF"; fg = "#1A1A1A"; link = "#1E5BE6"; dim = "#666666";
                break;
            default:
                bg = "#16171B"; fg = "#E2E2E6"; link = "#7DB0FF"; dim = "#8E9099";
        }
        web.coverUntilFirstPaint(android.graphics.Color.parseColor(bg));
        String font = prefs.getBoolean("serif", true) ? "Georgia, 'Noto Serif', serif" : "'Roboto', sans-serif";
        int size = prefs.getInt("size", 110);
        String title = article.optString("title");
        String by = article.optString("byline");
        String siteName = article.optString("siteName");
        String meta = (by.isEmpty() || "null".equals(by) ? "" : by) + (siteName.isEmpty() || "null".equals(siteName) ? "" : (by.isEmpty() || "null".equals(by) ? "" : " · ") + siteName);
        String html = "<!DOCTYPE html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width, initial-scale=1'>"
                + "<style>html{background:" + bg + ";}body{margin:0;padding:18px 20px 60px;color:" + fg + ";background:" + bg + ";font-family:" + font
                + ";font-size:" + size + "%;line-height:1.6;word-wrap:break-word;}"
                + "h1{font-size:1.6em;line-height:1.25;margin:.2em 0 .3em;}.meta{color:" + dim + ";font-size:.85em;margin-bottom:1.4em;font-family:sans-serif;}"
                + "a{color:" + link + ";}img,video,figure,iframe{max-width:100%;height:auto;}figure{margin:1em 0;}figcaption{color:" + dim + ";font-size:.85em;}"
                + "pre,code{white-space:pre-wrap;font-size:.9em;}blockquote{border-left:3px solid " + dim + ";margin:1em 0;padding-left:1em;color:" + dim + ";}"
                + "table{max-width:100%;display:block;overflow-x:auto;}</style></head><body>"
                + "<h1>" + escape(title) + "</h1>" + (meta.isEmpty() ? "" : "<div class='meta'>" + escape(meta) + "</div>")
                + article.optString("content") + "</body></html>";
        session.load(new GeckoSession.Loader().data(html, "text/html"));
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.releaseSession();
        if (session != null) session.close();
        super.onDestroy();
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
