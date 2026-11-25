package cz.peki.web;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ImageView;
import org.json.JSONObject;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.ScriptHandler;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.io.ByteArrayInputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hlavní okno prohlížeče. Jádro je systémový WebView (Chromium). Rozložení podle Waterfoxu pro Android:
 * adresní řádek dole, vedle počítadlo panelů a menu.
 */
public class BrowserActivity extends Activity {
    private static final String HOME = "about:blank";
    private static final int REQ_FILE = 1;
    private static final int REQ_HISTORY = 2;
    private static final int REQ_BOOKMARKS = 3;

    /** Jeden panel = jeden WebView. */
    private static final class Tab {
        WebView web;
        boolean desktop;
        boolean external;   // otevřený jinou aplikací – Zpět na začátku ho zavře a vrátí se tam
        Tab parent;         // panel, ze kterého vznikl (target=_blank)
        String pending;     // obnovený panel se načte až při prvním zobrazení
        volatile String pageHost;   // pro blokování (čte se mimo hlavní vlákno)
        final AtomicInteger blocked = new AtomicInteger();
        final List<String> blockedLog = java.util.Collections.synchronizedList(new ArrayList<>());
        ScriptHandler docScript;    // skripty a styly vkládané na začátek dokumentu
        int extVersion = -1;
        ScriptHandler filterScript; // skrývání prvků a skriptlety uBO
        int filterVersion = -1;
        String upgradedHost;        // host, u kterého jsme přešli z http na https (kvůli případné chybě)
        boolean priv;               // anonymní panel (vlastní profil WebView, nic se neukládá)
        Bitmap thumb;               // náhled pro mřížku panelů

        String url() {
            return pending != null ? pending : web.getUrl();
        }
    }

    private final List<Tab> tabs = new ArrayList<>();
    private Tab current;

    private SharedPreferences prefs;
    private HistoryDb history;
    private Filters filters;
    private Extensions extensions;
    private String mobileUa;
    private String desktopUa;

    private FrameLayout frame;
    private FrameLayout webHolder;
    private ProgressBar progress;
    private LinearLayout suggestBox;
    private LinearLayout toolbar;
    private EditText urlField;
    private TextView tabsButton;
    private LinearLayout findBar;
    private EditText findField;
    private TextView findCount;
    private FrameLayout tabsOverlay;
    private FrameLayout fullscreen;
    private View customView;
    private WebChromeClient.CustomViewCallback customCallback;
    private ValueCallback<Uri[]> fileCallback;

    // skrývání lišty při rolování
    private boolean barHidden;
    private int scrollAcc;

    // tah po adresním řádku = přepnutí panelu
    private float swipeDownX, swipeDownY;
    private boolean swiping;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("browser", MODE_PRIVATE);
        history = HistoryDb.get(this);
        filters = Filters.get(this);
        filters.updateIfOld();
        filters.setOnChanged(() -> {
            for (Tab t : tabs) syncScripts(t);
        });
        extensions = Extensions.get(this);
        extensions.updateIfOld();
        initUserAgents();
        buildUi();

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }

        dropPrivateProfile();   // anonymní data z minula (kdyby aplikace spadla)
        loadPrefs();
        if (Prefs.restoreTabs(this)) restoreSession();
        if (!handleIntent(getIntent()) && tabs.isEmpty()) {
            switchTo(newTab(HOME));
        }
        if (isHome(current)) focusUrl();
        showLastCrash();
    }

    /** Když aplikace minule spadla, ukáže uložený výpis (jde zkopírovat a poslat). */
    private void showLastCrash() {
        java.io.File f = new java.io.File(getFilesDir(), PekiApp.CRASH_FILE);
        if (!f.exists()) return;
        String text;
        try {
            text = new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            text = String.valueOf(e);
        }
        f.delete();
        String report = text;
        TextView tv = Ui.text(this, report, 11, Ui.TEXT);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(20), dp(8), dp(20), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new android.app.AlertDialog.Builder(this)
                .setTitle("PBrowser minule spadl")
                .setView(sv)
                .setPositiveButton("Kopírovat", (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("PBrowser pád", report));
                    Toast.makeText(this, "Zkopírováno", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Zavřít", null)
                .show();
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        frame = new FrameLayout(this);
        frame.setBackgroundColor(Ui.BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        webHolder = new FrameLayout(this);
        webHolder.setBackgroundColor(0xFFFFFFFF);
        root.addView(webHolder, new LinearLayout.LayoutParams(-1, 0, 1f));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x00000000));
        progress.setVisibility(View.GONE);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM);
        webHolder.addView(progress, plp);
        homeView = new ScrollView(this);
        homeView.setBackgroundColor(Ui.BG);
        homeView.setFillViewport(true);
        homeView.setVisibility(View.GONE);
        webHolder.addView(homeView, webHolder.indexOfChild(progress), new FrameLayout.LayoutParams(-1, -1));

        // návrhy z historie při psaní adresy
        suggestBox = new LinearLayout(this);
        suggestBox.setOrientation(LinearLayout.VERTICAL);
        suggestBox.setBackgroundColor(Ui.CARD);
        suggestBox.setVisibility(View.GONE);
        root.addView(suggestBox, new LinearLayout.LayoutParams(-1, -2));

        // --- spodní lišta
        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(Ui.BG);
        toolbar.setPadding(dp(8), dp(6), dp(4), dp(6));
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));

        urlField = new EditText(this);
        urlField.setSingleLine(true);
        urlField.setTextSize(15);
        urlField.setTextColor(Ui.TEXT);
        urlField.setHintTextColor(Ui.TEXT_DIM);
        urlField.setHint("Hledat nebo zadat adresu");
        urlField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlField.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        urlField.setSelectAllOnFocus(true);
        urlField.setBackground(Ui.round(Ui.CARD, dp(20)));
        urlField.setPadding(dp(16), dp(10), dp(16), dp(10));
        urlField.setOnEditorActionListener((v, id, ev) -> {
            boolean enter = ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN;
            if (id == EditorInfo.IME_ACTION_GO || enter) {
                go(urlField.getText().toString());
                return true;
            }
            return false;
        });
        urlField.setOnFocusChangeListener((v, has) -> {
            if (has) {
                urlField.setText(isHome(current) ? "" : current.url());
                urlField.selectAll();
            } else {
                hideSuggestions();
                showUrl();
            }
        });
        urlField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                if (urlField.hasFocus()) showSuggestions(s.toString().trim());
            }
        });
        urlField.setOnTouchListener(this::onUrlTouch);
        toolbar.addView(urlField, new LinearLayout.LayoutParams(0, -2, 1f));

        ImageView plus = icon(R.drawable.ic_add, Ui.TEXT);
        plus.setOnClickListener(v -> {
            switchTo(newTab(HOME));
            focusUrl();
        });
        LinearLayout.LayoutParams plp2 = new LinearLayout.LayoutParams(dp(40), dp(40));
        plp2.leftMargin = dp(6);
        toolbar.addView(plus, plp2);

        tabsButton = Ui.text(this, "1", 13, Ui.TEXT);
        tabsButton.setGravity(Gravity.CENTER);
        GradientDrawable box = new GradientDrawable();
        box.setCornerRadius(dp(5));
        box.setStroke(dp(2), Ui.TEXT);
        tabsButton.setBackground(box);
        tabsButton.setOnClickListener(v -> showTabs());
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(24), dp(24));
        tlp.leftMargin = dp(6);
        tlp.rightMargin = dp(4);
        toolbar.addView(tabsButton, tlp);

        ImageView menu = icon(R.drawable.ic_more_vert, Ui.TEXT);
        menu.setOnClickListener(v -> showMenu());
        toolbar.addView(menu, new LinearLayout.LayoutParams(dp(44), dp(40)));

        // --- hledání na stránce (místo spodní lišty)
        findBar = new LinearLayout(this);
        findBar.setOrientation(LinearLayout.HORIZONTAL);
        findBar.setGravity(Gravity.CENTER_VERTICAL);
        findBar.setBackgroundColor(Ui.BG);
        findBar.setPadding(dp(8), dp(6), dp(4), dp(6));
        findBar.setVisibility(View.GONE);
        findField = new EditText(this);
        findField.setSingleLine(true);
        findField.setTextSize(15);
        findField.setTextColor(Ui.TEXT);
        findField.setHintTextColor(Ui.TEXT_DIM);
        findField.setHint("Najít na stránce");
        findField.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        findField.setBackground(Ui.round(Ui.CARD, dp(20)));
        findField.setPadding(dp(16), dp(10), dp(16), dp(10));
        findField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                if (current != null) current.web.findAllAsync(s.toString());
            }
        });
        findField.setOnEditorActionListener((v, id, ev) -> {
            if (current != null) current.web.findNext(true);
            return true;
        });
        findBar.addView(findField, new LinearLayout.LayoutParams(0, -2, 1f));
        findCount = Ui.text(this, "", 13, Ui.TEXT_DIM);
        findCount.setPadding(dp(10), 0, dp(4), 0);
        findBar.addView(findCount);
        findBar.addView(Ui.iconButton(this, "▲", v -> current.web.findNext(false)));
        findBar.addView(Ui.iconButton(this, "▼", v -> current.web.findNext(true)));
        findBar.addView(Ui.iconButton(this, "✕", v -> closeFind()));
        root.addView(findBar, new LinearLayout.LayoutParams(-1, -2));

        // --- přehled panelů
        tabsOverlay = new FrameLayout(this);
        tabsOverlay.setBackgroundColor(Ui.BG);
        tabsOverlay.setVisibility(View.GONE);
        tabsOverlay.setClickable(true);
        frame.addView(tabsOverlay, new FrameLayout.LayoutParams(-1, -1));

        // --- video na celou obrazovku
        fullscreen = new FrameLayout(this);
        fullscreen.setBackgroundColor(0xFF000000);
        fullscreen.setVisibility(View.GONE);
        frame.addView(fullscreen, new FrameLayout.LayoutParams(-1, -1));

        setContentView(frame);
        Ui.edgeToEdge(this, frame);
    }

    // ------------------------------------------------------------------ panely

    @SuppressLint("SetJavaScriptEnabled")
    private Tab newTab(String url) {
        return newTab(url, false);
    }

    static final String PRIVATE_PROFILE = "anonymni";
    static final boolean MULTI_PROFILE = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE);

    private Tab newTab(String url, boolean priv) {
        Tab t = new Tab();
        PWebView w = new PWebView(this);
        t.web = w;
        t.priv = priv && MULTI_PROFILE;
        if (t.priv) {
            // vlastní cookies, úložiště a mezipaměť – musí se nastavit dřív než cokoli jiného
            androidx.webkit.ProfileStore.getInstance().getOrCreateProfile(PRIVATE_PROFILE);
            WebViewCompat.setProfile(w, PRIVATE_PROFILE);
        }
        w.setOnTouchListener(this::onWebTouch);
        WebSettings s = w.getSettings();
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(true);
        s.setGeolocationEnabled(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        t.desktop = Prefs.desktop(this);
        s.setUserAgentString(t.desktop ? desktopUa : mobileUa);
        applySettings(t);

        w.setWebViewClient(new Client(t));
        w.setWebChromeClient(new Chrome(t));
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            // GM_xmlhttpRequest z uživatelských skriptů jde přes aplikaci (bez omezení CORS)
            WebViewCompat.addWebMessageListener(w, "PekiGM", java.util.Collections.singleton("*"),
                    (view, message, origin, isMainFrame, reply) -> {
                        if (message.getData() != null) extensions.gmRequest(message.getData(), reply::postMessage);
                    });
        }
        w.addJavascriptInterface(filters.bridge, "PekiCos");
        if (DOC_START) {
            // sběr videí na X (pro „Stáhnout video“)
            WebViewCompat.addDocumentStartJavaScript(w, xVideoScript(), new java.util.HashSet<>(java.util.Arrays.asList(
                    "https://x.com", "https://*.x.com", "https://twitter.com", "https://*.twitter.com")));
        }
        syncScripts(t);
        w.setDownloadListener((dlUrl, ua, disposition, mime, length) -> download(dlUrl, ua, disposition, mime));
        w.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            if (t == current) onPageScroll(y, y - oy);
        });
        w.setFindListener((active, count, done) -> {
            if (t == current) findCount.setText(count == 0 ? "0/0" : (active + 1) + "/" + count);
        });

        tabs.add(t);
        if (url != null) w.loadUrl(url);
        updateTabCount();
        return t;
    }

    private void switchTo(Tab t) {
        if (t == current) return;
        if (current != null) {
            captureThumb(current);
            webHolder.removeView(current.web);
            current.web.onPause();
        }
        current = t;
        webHolder.addView(t.web, 0, new FrameLayout.LayoutParams(-1, -1));
        t.web.onResume();
        if (t.pending != null) {
            t.web.loadUrl(t.pending);
            t.pending = null;
        }
        int p = t.web.getProgress();
        progress.setVisibility(p < 100 && !isHome(t) ? View.VISIBLE : View.GONE);
        progress.setProgress(p);
        closeFind();
        showBar();
        showUrl();
        updateHome();
        urlField.setBackground(Ui.round(t.priv ? 0xFF2A1F45 : Ui.CARD, dp(20)));
        urlField.setHint(t.priv ? "Anonymní panel – hledat nebo zadat adresu" : "Hledat nebo zadat adresu");
    }

    private void closeTab(Tab t) {
        int i = tabs.indexOf(t);
        if (i < 0) return;
        tabs.remove(i);
        for (Tab o : tabs) if (o.parent == t) o.parent = null;
        if (t == current) {
            webHolder.removeView(t.web);
            current = null;
            if (tabs.isEmpty()) {
                switchTo(newTab(HOME));
            } else {
                Tab next = t.parent != null && tabs.contains(t.parent) ? t.parent : tabs.get(Math.max(0, i - 1));
                switchTo(next);
            }
        }
        t.web.stopLoading();
        t.web.destroy();
        updateTabCount();
        if (t.priv) {
            boolean more = false;
            for (Tab o : tabs) if (o.priv) more = true;
            if (!more) main.postDelayed(BrowserActivity::dropPrivateProfile, 500);
        }
    }

    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    /** Smaže anonymní profil i s cookies a daty (jen když ho žádný panel nepoužívá). */
    static void dropPrivateProfile() {
        if (!MULTI_PROFILE) return;
        try {
            androidx.webkit.ProfileStore.getInstance().deleteProfile(PRIVATE_PROFILE);
        } catch (Exception ignored) {
        }
    }

    private void updateTabCount() {
        int n = tabs.size();
        tabsButton.setText(n > 99 ? ":D" : String.valueOf(n));
    }

    /** Náhled aktuálního panelu (zmenšený snímek stránky). */
    private void captureThumb(Tab t) {
        if (t == null || t.web.getWidth() == 0 || isHome(t)) return;
        try {
            int w = t.web.getWidth() / 3, h = Math.min(t.web.getHeight(), t.web.getWidth() * 4 / 3) / 3;
            Bitmap b = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.RGB_565);
            android.graphics.Canvas c = new android.graphics.Canvas(b);
            c.scale(1f / 3, 1f / 3);
            c.translate(-t.web.getScrollX(), -t.web.getScrollY());
            t.web.draw(c);
            t.thumb = b;
        } catch (Throwable ignored) {
        }
    }

    /** Přehled panelů jako mřížka s náhledy (jako ve Waterfoxu); anonymní panely zvlášť. */
    private void showTabs() {
        hideKeyboard();
        captureThumb(current);
        tabsOverlay.removeAllViews();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        tabsOverlay.addView(col, new FrameLayout.LayoutParams(-1, -1));

        int normal = 0, anon = 0;
        for (Tab t : tabs) if (t.priv) anon++; else normal++;
        boolean showPriv = current != null && current.priv;

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(12), dp(8), dp(4), dp(8));
        TextView tabN = Ui.text(this, "Panely " + normal, 15, Ui.TEXT);
        TextView tabA = Ui.text(this, "Anonymní " + anon, 15, Ui.TEXT);
        for (TextView seg : new TextView[]{tabN, tabA}) {
            seg.setPadding(dp(14), dp(8), dp(14), dp(8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(6);
            head.addView(seg, lp);
        }
        tabN.setBackground(Ui.round(showPriv ? Ui.CARD_HI : Ui.ACCENT, dp(18)));
        tabA.setBackground(Ui.round(showPriv ? PRIV : Ui.CARD_HI, dp(18)));
        head.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        TextView closeAll = Ui.text(this, "Zavřít vše", 14, Ui.WARN);
        closeAll.setPadding(dp(10), dp(10), dp(10), dp(10));
        head.addView(closeAll);
        head.addView(Ui.iconButton(this, "✕", v -> tabsOverlay.setVisibility(View.GONE)));
        col.addView(head);

        ScrollView scroll = new ScrollView(this);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(10), 0, dp(10), dp(12));
        scroll.addView(grid);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        Runnable[] fill = new Runnable[1];
        boolean[] priv = {showPriv};
        fill[0] = () -> {
            grid.removeAllViews();
            tabN.setBackground(Ui.round(priv[0] ? Ui.CARD_HI : Ui.ACCENT, dp(18)));
            tabA.setBackground(Ui.round(priv[0] ? PRIV : Ui.CARD_HI, dp(18)));
            LinearLayout row = null;
            int shown = 0;
            for (Tab t : tabs) {
                if (t.priv != priv[0]) continue;
                if (row == null || row.getChildCount() == 2) {
                    row = new LinearLayout(this);
                    grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
                }
                row.addView(tabCard(t, fill[0]), cardParams());
                shown++;
            }
            if (row != null && row.getChildCount() == 1) row.addView(new View(this), cardParams());
            if (shown == 0) {
                TextView empty = Ui.text(this, priv[0]
                        ? (MULTI_PROFILE ? "Žádné anonymní panely. Nic z nich se neukládá – historie, cookies ani data webů; po zavření posledního se všechno smaže."
                        : "Tahle verze Android System WebView neumí oddělená data – anonymní panely nejdou. Aktualizuj WebView.")
                        : "Žádné panely.", 14, Ui.TEXT_DIM);
                empty.setPadding(dp(8), dp(16), dp(8), dp(16));
                grid.addView(empty);
            }
        };
        tabN.setOnClickListener(v -> {
            priv[0] = false;
            fill[0].run();
        });
        tabA.setOnClickListener(v -> {
            priv[0] = true;
            fill[0].run();
        });
        closeAll.setOnClickListener(v -> {
            for (Tab t : new ArrayList<>(tabs)) if (t.priv == priv[0]) closeTab(t);
            tabsOverlay.setVisibility(View.GONE);
            if (isHome(current)) focusUrl();
        });
        fill[0].run();

        TextView add = Ui.text(this, "+  Nový panel", 16, Ui.TEXT);
        add.setGravity(Gravity.CENTER);
        add.setPadding(0, dp(14), 0, dp(14));
        add.setBackground(Ui.round(Ui.ACCENT, dp(24)));
        add.setOnClickListener(v -> {
            switchTo(newTab(HOME, priv[0]));
            tabsOverlay.setVisibility(View.GONE);
            focusUrl();
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.setMargins(dp(16), dp(8), dp(16), dp(16));
        col.addView(add, alp);

        tabsOverlay.setVisibility(View.VISIBLE);
    }

    static final int PRIV = 0xFF6B3FD1;   // barva anonymních panelů

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(5), dp(5), dp(5), dp(5));
        return lp;
    }

    private View tabCard(Tab t, Runnable refresh) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = Ui.round(Ui.CARD, dp(16));
        if (t == current) bg.setStroke(dp(2), t.priv ? PRIV : Ui.ACCENT);
        card.setBackground(bg);
        card.setClipToOutline(true);
        card.setPadding(dp(2), dp(2), dp(2), dp(2));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(2), 0, 0);
        Bitmap ic = isHome(t) ? null : Bookmarks.get(this).icon(t.pageHost != null ? t.pageHost : Uri.parse(String.valueOf(t.url())).getHost());
        if (ic != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(ic);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(16), dp(16));
            ilp.rightMargin = dp(6);
            top.addView(iv, ilp);
        }
        top.addView(Ui.line(this, tabTitle(t), 13, Ui.TEXT), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView x = Ui.iconButton(this, "✕", v -> {
            closeTab(t);
            if (tabsOverlay.getVisibility() == View.VISIBLE) refresh.run();
        });
        x.setTextSize(15);
        x.setMinWidth(dp(36));
        x.setMinHeight(dp(36));
        top.addView(x);
        card.addView(top);

        FrameLayout shot = new FrameLayout(this);
        shot.setBackground(Ui.round(t.priv ? 0xFF1C1530 : 0xFF1A1C21, dp(12)));
        shot.setClipToOutline(true);
        if (t.thumb != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(t.thumb);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            shot.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        } else {
            ImageView iv = new ImageView(this);
            iv.setImageResource(isHome(t) ? R.drawable.ic_add : R.drawable.ic_public);
            iv.setColorFilter(t.priv ? 0xFFB79CFF : Ui.ACCENT_LIGHT);
            shot.addView(iv, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        }
        card.addView(shot, new LinearLayout.LayoutParams(-1, dp(190)));
        card.setOnClickListener(v -> {
            switchTo(t);
            tabsOverlay.setVisibility(View.GONE);
        });
        return card;
    }

    private String tabTitle(Tab t) {
        if (isHome(t)) return "Nový panel";
        String title = t.pending != null ? null : t.web.getTitle();
        return title == null || title.isEmpty() ? displayUrl(t.url()) : title;
    }

    // ------------------------------------------------------------------ adresa a navigace

    private void go(String input) {
        String url = toUrl(input, Prefs.searchUrl(this));
        if (url == null) return;
        hideKeyboard();
        urlField.clearFocus();
        if (offerInstall(url)) return;
        current.web.loadUrl(url);
        current.web.requestFocus();
    }

    /** Odkaz na .user.js / .user.css → nabídne instalaci místo otevření. */
    private boolean offerInstall(String url) {
        String type = UserExt.installType(url);
        if (type == null) return false;
        Toast.makeText(this, "Načítám " + (UserExt.CSS.equals(type) ? "styl" : "skript") + "…", Toast.LENGTH_SHORT).show();
        extensions.fetch(url, type, (p, err) -> {
            if (isFinishing()) return;
            if (p == null) Toast.makeText(this, err, Toast.LENGTH_LONG).show();
            else ExtensionsActivity.confirmInstall(this, p, () -> {
                for (Tab x : tabs) syncScripts(x);
                if (!isHome(current)) current.web.reload();
            });
        });
        return true;
    }

    private String xVideoJs;

    private String xVideoScript() {
        if (xVideoJs == null) {
            try (java.io.InputStream in = getAssets().open("xvideo.js")) {
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                xVideoJs = b.toString("UTF-8");
            } catch (java.io.IOException e) {
                xVideoJs = "";
            }
        }
        return xVideoJs;
    }

    private static final boolean DOC_START = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);

    /** Zaregistruje v panelu aktuální sadu skriptů a stylů (spustí se od dalšího načtení stránky). */
    private void syncScripts(Tab t) {
        if (!DOC_START) return;
        if (t.filterVersion != filters.version()) {
            if (t.filterScript != null) {
                t.filterScript.remove();
                t.filterScript = null;
            }
            String fjs = filters.documentStartScript();
            if (fjs != null) t.filterScript = WebViewCompat.addDocumentStartJavaScript(t.web, fjs, java.util.Collections.singleton("*"));
            t.filterVersion = filters.version();
        }
        if (t.extVersion == extensions.version()) return;
        if (t.docScript != null) {
            t.docScript.remove();
            t.docScript = null;
        }
        String js = extensions.documentStartScript();
        if (js != null) t.docScript = WebViewCompat.addDocumentStartJavaScript(t.web, js, java.util.Collections.singleton("*"));
        t.extVersion = extensions.version();
    }

    /** Náhradní cesta pro starší WebView: vloží skripty a styly po zobrazení / načtení stránky. */
    private void inject(WebView view, String url, boolean early) {
        if (DOC_START) return;   // o vše se stará skript registrovaný v syncScripts()
        if (early) {
            String fjs = filters.documentStartScript();
            if (fjs != null) view.evaluateJavascript(fjs, null);
        }
        String js = extensions.scriptsFor(url, early);
        if (js != null) view.evaluateJavascript(js, null);
    }

    /** Text z adresního řádku → adresa, nebo vyhledávání. */
    static String toUrl(String s, String search) {
        s = s.trim();
        if (s.isEmpty()) return null;
        String lower = s.toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("about:")) return s;
        if (!s.contains(" ") && (s.contains(".") || lower.startsWith("localhost")) && !s.endsWith(".")) {
            return "https://" + s;
        }
        try {
            return search + URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return search + s;
        }
    }

    /** Zkrácená adresa pro zobrazení v liště: bez https:// a www. */
    static String displayUrl(String url) {
        if (url == null) return "";
        String u = url;
        if (u.startsWith("https://")) u = u.substring(8);
        if (u.startsWith("www.")) u = u.substring(4);
        if (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private void showUrl() {
        if (current == null || urlField.hasFocus()) return;
        urlField.setText(isHome(current) ? "" : displayUrl(current.url()));
    }

    private static boolean isHome(Tab t) {
        if (t == null) return true;
        String u = t.url();
        return u == null || u.isEmpty() || HOME.equals(u);
    }

    private void focusUrl() {
        urlField.requestFocus();
        urlField.post(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.showSoftInput(urlField, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(frame.getWindowToken(), 0);
    }

    private void showSuggestions(String q) {
        suggestBox.removeAllViews();
        if (q.isEmpty() || !prefSuggest) {
            suggestBox.setVisibility(View.GONE);
            return;
        }
        List<HistoryDb.Entry> list = history.suggest(q, 6);
        if (list.isEmpty()) {
            suggestBox.setVisibility(View.GONE);
            return;
        }
        // nejlepší shoda nejblíž liště (dole)
        for (int i = list.size() - 1; i >= 0; i--) {
            HistoryDb.Entry e = list.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(20), dp(8), dp(20), dp(8));
            row.addView(Ui.line(this, e.title == null || e.title.isEmpty() ? displayUrl(e.url) : e.title, 15, Ui.TEXT));
            row.addView(Ui.line(this, displayUrl(e.url), 12, Ui.ACCENT_LIGHT));
            row.setOnClickListener(v -> go(e.url));
            suggestBox.addView(row);
        }
        suggestBox.setVisibility(View.VISIBLE);
    }

    private void hideSuggestions() {
        suggestBox.removeAllViews();
        suggestBox.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------------ nastavení

    private boolean prefHideBar = true, prefSwipe = true, prefSuggest = true, prefHistory = true;

    private void loadPrefs() {
        prefHideBar = Prefs.hideBar(this);
        prefSwipe = Prefs.swipeTabs(this);
        prefSuggest = Prefs.suggest(this);
        prefHistory = Prefs.history(this);
        if (!prefHideBar) showBar();
    }

    /** Nastavení, která se týkají WebView (při vytvoření panelu a po návratu z Nastavení). */
    @SuppressLint("SetJavaScriptEnabled")
    private void applySettings(Tab t) {
        WebSettings s = t.web.getSettings();
        boolean js = Prefs.javascript(this);
        if (s.getJavaScriptEnabled() != js) s.setJavaScriptEnabled(js);
        s.setJavaScriptCanOpenWindowsAutomatically(Prefs.popups(this));
        s.setTextZoom(Prefs.zoomFor(this, t.pageHost));
        CookieManager.getInstance().setAcceptThirdPartyCookies(t.web, Prefs.thirdPartyCookies(this));
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, Prefs.darkWeb(this));
        }
        // WebAuthn ve WebView vypnutý: Credential Manager cizí weby běžnému prohlížeči nepustí
        // (SecurityException CREDENTIAL_MANAGER_SET_ORIGIN → pád aplikace).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)
                && androidx.webkit.WebSettingsCompat.getWebAuthenticationSupport(s) != androidx.webkit.WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_NONE) {
            androidx.webkit.WebSettingsCompat.setWebAuthenticationSupport(s, androidx.webkit.WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_NONE);
        }
        // vyplňování ze správce hesel (systémová služba automatického vyplňování)
        t.web.setImportantForAutofill(Prefs.autofill(this) ? View.IMPORTANT_FOR_AUTOFILL_YES
                : View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
    }

    /** Ručně vyvolá nabídku správce hesel pro pole, ve kterém je kurzor. */
    private void requestAutofill() {
        android.view.autofill.AutofillManager am = getSystemService(android.view.autofill.AutofillManager.class);
        if (am == null || !am.isEnabled()) {
            Toast.makeText(this, "Není nastavená služba automatického vyplňování (Nastavení → Soukromí)", Toast.LENGTH_LONG).show();
            return;
        }
        current.web.requestFocus();
        am.requestAutofill(current.web);
    }

    // ------------------------------------------------------------------ lišta: skrývání a přepínání panelů

    /** Rolování dolů lištu schová, nahoru (nebo návrat na začátek stránky) ji vrátí. */
    private void onPageScroll(int y, int dy) {
        if (!prefHideBar) return;
        if (urlField.hasFocus() || findBar.getVisibility() == View.VISIBLE || swiping) return;
        if (y <= 0) {
            scrollAcc = 0;
            showBar();
            return;
        }
        if (dy == 0) return;
        if ((dy > 0) != (scrollAcc > 0)) scrollAcc = 0;
        scrollAcc += dy;
        if (scrollAcc > dp(24)) hideBar();
        else if (scrollAcc < -dp(24)) showBar();
    }

    private void hideBar() {
        if (barHidden) return;
        barHidden = true;
        toolbar.animate().cancel();
        toolbar.animate().translationY(toolbar.getHeight()).setDuration(160).withEndAction(() -> {
            // až po animaci, ať se stránka nepřeskládává při každém pixelu
            if (barHidden) toolbar.setVisibility(View.GONE);
        });
    }

    private void showBar() {
        if (!barHidden) return;
        barHidden = false;
        toolbar.animate().cancel();
        if (findBar.getVisibility() == View.VISIBLE) return;
        toolbar.setVisibility(View.VISIBLE);
        toolbar.setTranslationY(toolbar.getHeight() > 0 ? toolbar.getHeight() : dp(56));
        toolbar.animate().translationY(0).setDuration(160).withEndAction(null);
    }

    /**
     * Vodorovný tah po adresním řádku přepne panel (doleva = další, doprava = předchozí), jako ve Waterfoxu.
     * Klepnutí funguje dál normálně – do pole se jen píše.
     */
    private boolean onUrlTouch(View v, MotionEvent ev) {
        if (!prefSwipe && !swiping) return false;
        if (urlField.hasFocus()) return false;
        float x = ev.getRawX();
        float y = ev.getRawY();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                swipeDownX = x;
                swipeDownY = y;
                swiping = false;
                return false;
            case MotionEvent.ACTION_MOVE: {
                float dx = x - swipeDownX;
                if (!swiping) {
                    if (tabs.size() < 2 || Math.abs(dx) < dp(16) || Math.abs(dx) < 2 * Math.abs(y - swipeDownY)) return false;
                    swiping = true;
                    urlField.cancelLongPress();
                    MotionEvent cancel = MotionEvent.obtain(ev);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    urlField.onTouchEvent(cancel);
                    cancel.recycle();
                }
                int i = tabs.indexOf(current);
                boolean edge = (dx < 0 && i >= tabs.size() - 1) || (dx > 0 && i <= 0);
                urlField.setTranslationX(edge ? dx / 4 : dx);   // na kraji seznamu jen „pruží“
                urlField.setAlpha(1f - Math.min(0.6f, Math.abs(dx) / urlField.getWidth()));
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!swiping) return false;
                swiping = false;
                float dx = x - swipeDownX;
                int i = tabs.indexOf(current) + (dx < 0 ? 1 : -1);
                int w = urlField.getWidth();
                if (ev.getActionMasked() == MotionEvent.ACTION_UP && Math.abs(dx) > w / 4f && i >= 0 && i < tabs.size()) {
                    Tab target = tabs.get(i);
                    float out = dx < 0 ? -w : w;
                    urlField.animate().translationX(out).alpha(0f).setDuration(120).withEndAction(() -> {
                        switchTo(target);
                        urlField.setTranslationX(-out);
                        urlField.animate().translationX(0).alpha(1f).setDuration(160).withEndAction(null);
                    });
                } else {
                    urlField.animate().translationX(0).alpha(1f).setDuration(160).withEndAction(null);
                }
                return true;
            }
        }
        return swiping;
    }

    // ------------------------------------------------------------------ menu

    private ImageView icon(int res, int color) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(color);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(Ui.round(0x00000000, dp(20)));
        iv.setClickable(true);
        return iv;
    }

    /** Menu jako panel vysunutý zdola: dlaždice, řádky a karta aktuální stránky. */
    private void showMenu() {
        hideKeyboard();
        android.app.Dialog sheet = new android.app.Dialog(this);
        sheet.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        boolean page = !isHome(current);
        String host = current.pageHost;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(8), dp(14), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF0B0C0F);
        bg.setCornerRadii(new float[]{dp(28), dp(28), dp(28), dp(28), 0, 0, 0, 0});
        root.setBackground(bg);
        View handle = new View(this);
        handle.setBackground(Ui.round(0xFF5A5D66, dp(3)));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(40), dp(5));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(12);
        root.addView(handle, hlp);

        // --- karta 1: dlaždice a obecné položky
        LinearLayout c1 = sheetCard(root);
        LinearLayout tiles = new LinearLayout(this);
        tiles.setPadding(dp(10), dp(10), dp(10), dp(10));
        sheetTile(tiles, R.drawable.ic_star, "Oblíbené", sheet, 20);
        sheetTile(tiles, R.drawable.ic_history, "Historie", sheet, 4);
        sheetTile(tiles, R.drawable.ic_download, "Stahování", sheet, 15);
        sheetTile(tiles, R.drawable.ic_extension, "Rozšíření", sheet, 16);
        c1.addView(tiles);
        sheetDivider(c1);
        if (MULTI_PROFILE) sheetRow(c1, R.drawable.ic_visibility_off, "Nový anonymní panel", sheet, 22);
        sheetRow(c1, R.drawable.ic_shield, "Blokování reklam", sheet, 17);
        if (page && Prefs.autofill(this)) sheetRow(c1, R.drawable.ic_key, "Vyplnit přihlášení", sheet, 14);
        sheetRow(c1, R.drawable.ic_settings, "Nastavení", sheet, 11);

        // --- karta 2: aktuální stránka
        if (page) {
            LinearLayout c2 = sheetCard(root);
            LinearLayout head = new LinearLayout(this);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(dp(20), dp(8), dp(8), dp(8));
            head.setBackgroundColor(0xFF1A1C21);
            String title = current.web.getTitle();
            TextView name = Ui.line(this, host != null ? displayUrl(host) : (title == null ? "" : title), 18, Ui.TEXT);
            head.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            if (filters.isEnabled() && host != null) {
                boolean on = !filters.isSiteOff(host);
                LinearLayout shield = new LinearLayout(this);
                shield.setGravity(Gravity.CENTER_VERTICAL);
                shield.setPadding(dp(8), dp(6), dp(8), dp(6));
                shield.setClickable(true);
                ImageView si = new ImageView(this);
                si.setImageResource(on ? R.drawable.ic_shield : R.drawable.ic_remove_moderator);
                si.setColorFilter(on ? Ui.ACCENT_LIGHT : Ui.TEXT_DIM);
                shield.addView(si, new LinearLayout.LayoutParams(dp(26), dp(26)));
                if (on) {
                    TextView cnt = Ui.text(this, String.valueOf(current.blocked.get()), 13, Ui.ACCENT_LIGHT);
                    cnt.setPadding(dp(4), 0, 0, 0);
                    shield.addView(cnt);
                }
                shield.setOnClickListener(v -> {
                    sheet.dismiss();
                    onMenu(10);
                    Toast.makeText(this, on ? "Blokování na " + displayUrl(host) + " vypnuto" : "Blokování zapnuto", Toast.LENGTH_SHORT).show();
                });
                head.addView(shield);
            }
            boolean fav = Bookmarks.get(this).byUrl(current.url()) != null;
            ImageView star = icon(fav ? R.drawable.ic_star_fill : R.drawable.ic_star, fav ? Ui.ACCENT_LIGHT : Ui.TEXT);
            star.setOnClickListener(v -> {
                sheet.dismiss();
                onMenu(21);
            });
            head.addView(star, new LinearLayout.LayoutParams(dp(48), dp(44)));
            ImageView share = icon(R.drawable.ic_share, Ui.TEXT);
            share.setOnClickListener(v -> {
                sheet.dismiss();
                onMenu(7);
            });
            head.addView(share, new LinearLayout.LayoutParams(dp(48), dp(44)));
            c2.addView(head);

            sheetRow(c2, R.drawable.ic_search, "Najít na stránce", sheet, 5);
            sheetRow(c2, R.drawable.ic_format_size, "Velikost písma", sheet, 23);
            sheetRow(c2, R.drawable.ic_movie, "Stáhnout video", sheet, 18);
            TextView desk = sheetRow(c2, R.drawable.ic_desktop_windows, "Verze pro počítač", sheet, 6);
            if (current.desktop) desk.setTextColor(Ui.ACCENT_LIGHT);
            if (filters.isEnabled() && host != null) sheetRow(c2, R.drawable.ic_list_alt, "Zablokované požadavky", sheet, 13);
            sheetRow(c2, R.drawable.ic_open_in_new, "Otevřít v jiné aplikaci", sheet, 8);

            // spodní řada ikon
            sheetDivider(c2);
            LinearLayout bar = new LinearLayout(this);
            bar.setPadding(dp(8), dp(4), dp(8), dp(8));
            sheetIcon(bar, R.drawable.ic_arrow_forward, sheet, 1, current.web.canGoForward());
            sheetIcon(bar, R.drawable.ic_refresh, sheet, 2, true);
            sheetIcon(bar, R.drawable.ic_close, sheet, 9, true);
            sheetIcon(bar, R.drawable.ic_power_settings_new, sheet, 19, true);
            c2.addView(bar);
        }

        sheet.setContentView(root);
        android.view.Window w = sheet.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(0.5f);
            w.setWindowAnimations(android.R.style.Animation_InputMethod);
        }
        sheet.show();
    }

    private LinearLayout sheetCard(LinearLayout root) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.round(0xFF15171B, dp(24)));
        c.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        root.addView(c, lp);
        return c;
    }

    private void sheetDivider(LinearLayout parent) {
        View d = new View(this);
        d.setBackgroundColor(0xFF2A2D33);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
        lp.leftMargin = dp(16);
        lp.rightMargin = dp(16);
        parent.addView(d, lp);
    }

    private void sheetTile(LinearLayout row, int icon, String label, android.app.Dialog sheet, int action) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(14), 0, dp(12));
        t.setBackground(Ui.round(0xFF1E2026, dp(20)));
        t.setClickable(true);
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.ACCENT_LIGHT);
        t.addView(iv, new LinearLayout.LayoutParams(dp(28), dp(28)));
        TextView tv = Ui.line(this, label, 13, Ui.TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(4), dp(8), dp(4), 0);
        t.addView(tv);
        t.setOnClickListener(v -> {
            sheet.dismiss();
            onMenu(action);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.leftMargin = dp(4);
        lp.rightMargin = dp(4);
        row.addView(t, lp);
    }

    private TextView sheetRow(LinearLayout parent, int icon, String label, android.app.Dialog sheet, int action) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(20), dp(14), dp(20), dp(14));
        r.setClickable(true);
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.TEXT);
        r.addView(iv, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView tv = Ui.line(this, label, 17, Ui.TEXT);
        tv.setPadding(dp(20), 0, 0, 0);
        r.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
        r.setOnClickListener(v -> {
            sheet.dismiss();
            onMenu(action);
        });
        parent.addView(r);
        return tv;
    }

    private void sheetIcon(LinearLayout bar, int icon, android.app.Dialog sheet, int action, boolean enabled) {
        ImageView iv = icon(icon, Ui.TEXT);
        iv.setAlpha(enabled ? 1f : 0.3f);
        iv.setEnabled(enabled);
        iv.setOnClickListener(v -> {
            sheet.dismiss();
            onMenu(action);
        });
        bar.addView(iv, new LinearLayout.LayoutParams(0, dp(52), 1f));
    }

    private boolean onMenu(int action) {
        String url = current.url();
        switch (action) {
            case 1:
                current.web.goForward();
                return true;
            case 2:
                current.web.reload();
                return true;
            case 3:
                switchTo(newTab(HOME));
                focusUrl();
                return true;
            case 4:
                startActivityForResult(new Intent(this, HistoryActivity.class), REQ_HISTORY);
                return true;
            case 5:
                openFind();
                return true;
            case 6:
                current.desktop = !current.desktop;
                current.web.getSettings().setUserAgentString(current.desktop ? desktopUa : mobileUa);
                current.web.reload();
                return true;
            case 7:
                if (isHome(current)) return true;
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_TEXT, url);
                startActivity(Intent.createChooser(send, null));
                return true;
            case 8:
                if (isHome(current)) return true;
                Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                startActivity(Intent.createChooser(view, null));
                return true;
            case 9:
                closeTab(current);
                if (isHome(current)) focusUrl();
                return true;
            case 10:
                filters.setSiteOff(current.pageHost, !filters.isSiteOff(current.pageHost));
                current.web.reload();
                return true;
            case 11:
                startActivity(new Intent(this, SettingsActivity.class));
                return true;
            case 13:
                showBlockedLog();
                return true;
            case 14:
                requestAutofill();
                return true;
            case 15:
                startActivity(new Intent(this, DownloadsActivity.class));
                return true;
            case 20:
                startActivityForResult(new Intent(this, BookmarksActivity.class), REQ_BOOKMARKS);
                return true;
            case 21: {
                Bookmarks bm = Bookmarks.get(this);
                if (bm.byUrl(url) != null) {
                    bm.deleteUrl(url);
                    Toast.makeText(this, "Odebráno z oblíbených", Toast.LENGTH_SHORT).show();
                } else if (!isHome(current)) {
                    String t = current.web.getTitle();
                    bm.add(bm.quickAccess(), t == null || t.isEmpty() ? displayUrl(url) : t, url);
                    Toast.makeText(this, "Přidáno do Rychlého přístupu", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
            case 16:
                startActivity(new Intent(this, ExtensionsActivity.class));
                return true;
            case 17:
                startActivity(new Intent(this, FiltersActivity.class));
                return true;
            case 18:
                findVideos();
                return true;
            case 19:
                quitApp();
                return true;
            case 22:
                switchTo(newTab(HOME, true));
                focusUrl();
                return true;
            case 23:
                askZoom();
                return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ úvodní stránka

    private ScrollView homeView;
    private final java.util.concurrent.ExecutorService iconSaver = java.util.concurrent.Executors.newSingleThreadExecutor();

    /** Nový panel: místo prázdné stránky oblíbené a nejnavštěvovanější weby. */
    private void updateHome() {
        if (homeView == null) return;
        if (current == null || !isHome(current)) {
            homeView.setVisibility(View.GONE);
            return;
        }
        homeView.removeAllViews();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(40), dp(16), dp(24));
        homeView.addView(col);

        LinearLayout logo = new LinearLayout(this);
        logo.setGravity(Gravity.CENTER);
        ImageView li = new ImageView(this);
        li.setImageResource(R.mipmap.ic_launcher);
        logo.addView(li, new LinearLayout.LayoutParams(dp(52), dp(52)));
        TextView lt = Ui.text(this, "PBrowser", 26, Ui.TEXT);
        lt.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        lt.setPadding(dp(12), 0, 0, 0);
        logo.addView(lt);
        col.addView(logo);

        Bookmarks bm = Bookmarks.get(this);
        List<Bookmarks.Item> favs = bm.top(40);
        homeSection(col, Bookmarks.QUICK, v -> onMenu(20));
        LinearLayout grid = homeGrid(col);
        for (Bookmarks.Item f : favs) {
            homeTile(grid, f.title, f.url, () -> new android.app.AlertDialog.Builder(this)
                    .setTitle(f.title)
                    .setItems(new String[]{"Otevřít v novém panelu", "Odebrat z Rychlého přístupu"}, (d, w) -> {
                        if (w == 0) switchTo(newTab(f.url));
                        else {
                            bm.delete(f.id);
                            updateHome();
                        }
                    }).show());
        }
        if (favs.isEmpty()) {
            TextView hint = Ui.text(this, "Stránku sem přidáš hvězdičkou v menu (⋮). V Oblíbených můžeš do složky Rychlý přístup přesunout i cokoli dalšího.", 13, Ui.TEXT_DIM);
            hint.setPadding(dp(4), dp(4), dp(4), dp(8));
            col.addView(hint, col.indexOfChild(grid));
        }
        homeGridFinish(grid);
        homeView.setVisibility(View.VISIBLE);
    }

    private void homeSection(LinearLayout col, String title, View.OnClickListener more) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(28), dp(4), dp(8));
        row.addView(Ui.text(this, title, 15, Ui.ACCENT_LIGHT), new LinearLayout.LayoutParams(0, -2, 1f));
        if (more != null) {
            TextView all = Ui.text(this, "Vše ›", 14, Ui.TEXT_DIM);
            all.setOnClickListener(more);
            all.setPadding(dp(8), dp(4), dp(4), dp(4));
            row.addView(all);
        }
        col.addView(row);
    }

    /** Mřížka po čtyřech. */
    private LinearLayout homeGrid(LinearLayout col) {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        col.addView(g);
        return g;
    }

    private void homeTile(LinearLayout grid, String label, String url, Runnable longPress) {
        LinearLayout row = grid.getChildCount() == 0 ? null : (LinearLayout) grid.getChildAt(grid.getChildCount() - 1);
        if (row == null || row.getChildCount() >= 4) {
            row = new LinearLayout(this);
            grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(dp(4), dp(8), dp(4), dp(8));
        t.setClickable(true);
        FrameLayout circle = new FrameLayout(this);
        circle.setBackground(Ui.round(0xFF1E2026, dp(18)));
        String host = Uri.parse(url).getHost();
        Bitmap ic = Bookmarks.get(this).icon(host);
        if (ic != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(ic);
            circle.addView(iv, new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER));
        } else {
            String base = host == null ? "?" : (host.startsWith("www.") ? host.substring(4) : host);
            TextView letter = Ui.text(this, base.isEmpty() ? "?" : base.substring(0, 1).toUpperCase(), 22, Ui.ACCENT_LIGHT);
            letter.setGravity(Gravity.CENTER);
            circle.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        }
        t.addView(circle, new LinearLayout.LayoutParams(dp(56), dp(56)));
        TextView tv = Ui.line(this, label, 12, Ui.TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(6), 0, 0);
        t.addView(tv, new LinearLayout.LayoutParams(-1, -2));
        t.setOnClickListener(v -> {
            hideKeyboard();
            urlField.clearFocus();
            current.web.loadUrl(url);
        });
        t.setOnLongClickListener(v -> {
            longPress.run();
            return true;
        });
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
    }

    /** Doplní poslední řádek mřížky prázdnými místy, ať dlaždice nejsou roztažené. */
    private void homeGridFinish(LinearLayout grid) {
        if (grid.getChildCount() == 0) return;
        LinearLayout row = (LinearLayout) grid.getChildAt(grid.getChildCount() - 1);
        while (row.getChildCount() < 4) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
    }

    // ------------------------------------------------------------------ stahování videí

    private static final String FIND_VIDEOS = "(function(){var out=[],seen={};"
            + "var x=window.__pekiX;if(x){for(var i=x.order.length-1;i>=0;i--){var v=x.store[x.order[i]];if(v&&!seen[v.url]){seen[v.url]=1;out.push(v);}}}"
            + "document.querySelectorAll('video').forEach(function(v){var l=[v.currentSrc||v.src];"
            + "v.querySelectorAll('source').forEach(function(s){l.push(s.src);});"
            + "l.forEach(function(u){if(u&&/^https?:/.test(u)&&!seen[u]){seen[u]=1;out.push({url:u,text:document.title.slice(0,90),w:v.videoWidth,h:v.videoHeight,dur:Math.round((v.duration||0)*1000)});}});});"
            + "return JSON.stringify(out);})()";

    /** Najde videa na stránce (na X z dat timeline, jinde z prvků video) a nabídne stažení. */
    private void findVideos() {
        Tab t = current;
        t.web.evaluateJavascript(FIND_VIDEOS, result -> {
            List<JSONObject> videos = new ArrayList<>();
            try {
                Object v = new org.json.JSONTokener(result).nextValue();
                org.json.JSONArray a = new org.json.JSONArray(v instanceof String ? (String) v : "[]");
                for (int i = 0; i < a.length(); i++) videos.add(a.getJSONObject(i));
            } catch (Exception ignored) {
            }
            if (videos.isEmpty()) {
                boolean x = t.pageHost != null && (t.pageHost.endsWith("x.com") || t.pageHost.endsWith("twitter.com"));
                Toast.makeText(this, x ? "Zatím žádné video – otevři příspěvek s videem (nebo stránku obnov)"
                        : "Na stránce není video ke stažení", Toast.LENGTH_LONG).show();
                return;
            }
            String[] labels = new String[videos.size()];
            for (int i = 0; i < videos.size(); i++) {
                JSONObject o = videos.get(i);
                StringBuilder b = new StringBuilder();
                if (!o.optString("user").isEmpty()) b.append('@').append(o.optString("user")).append(": ");
                String text = o.optString("text");
                b.append(text.isEmpty() ? "video" : text);
                b.append("\n");
                if (o.optInt("h") > 0) b.append(o.optInt("w")).append('×').append(o.optInt("h")).append(" · ");
                long ms = o.optLong("dur");
                if (ms > 0) b.append(ms / 60000).append(':').append(String.format(java.util.Locale.ROOT, "%02d", (ms / 1000) % 60));
                if (o.optBoolean("gif")) b.append(" GIF");
                labels[i] = b.toString().trim();
            }
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Stáhnout video")
                    .setItems(labels, (d, w) -> {
                        JSONObject o = videos.get(w);
                        String url = o.optString("url");
                        String name = null;
                        if (!o.optString("tweet").isEmpty()) {
                            name = "x_" + o.optString("user").replaceAll("[^A-Za-z0-9_]", "") + "_" + o.optString("tweet") + ".mp4";
                        }
                        download(url, t.web.getSettings().getUserAgentString(), null, "video/mp4", name);
                    })
                    .setNegativeButton("Zavřít", null)
                    .show();
        });
    }

    /** Seznam zablokovaných požadavků na aktuální stránce (✕ zablokováno, ↪ nahrazeno). */
    private void showBlockedLog() {
        List<String> log;
        synchronized (current.blockedLog) {
            log = new ArrayList<>(current.blockedLog);
        }
        TextView tv = Ui.text(this, log.isEmpty() ? "Nic zablokováno." : android.text.TextUtils.join("\n\n", log), 12, Ui.TEXT);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(20), dp(12), dp(20), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Zablokováno: " + log.size())
                .setView(sv)
                .setPositiveButton("Zavřít", null)
                .show();
    }

    private void openFind() {
        toolbar.setVisibility(View.GONE);
        hideSuggestions();
        findBar.setVisibility(View.VISIBLE);
        findField.setText("");
        findCount.setText("");
        findField.requestFocus();
        findField.post(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.showSoftInput(findField, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void closeFind() {
        if (findBar.getVisibility() != View.VISIBLE) return;
        if (current != null) current.web.clearMatches();
        findBar.setVisibility(View.GONE);
        barHidden = true;
        showBar();
        hideKeyboard();
    }

    // ------------------------------------------------------------------ Zpět

    private void handleBack() {
        if (customView != null) {
            hideCustomView();
        } else if (tabsOverlay.getVisibility() == View.VISIBLE) {
            tabsOverlay.setVisibility(View.GONE);
        } else if (findBar.getVisibility() == View.VISIBLE) {
            closeFind();
        } else if (urlField.hasFocus()) {
            hideKeyboard();
            urlField.clearFocus();
            current.web.requestFocus();
        } else if (current.web.canGoBack()) {
            current.web.goBack();
        } else if (current.parent != null) {
            closeTab(current);
        } else if (current.external) {
            closeTab(current);
            moveTaskToBack(true);
        } else {
            moveTaskToBack(true);
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        handleBack();   // Android 8–12; od 13 jde Zpět přes OnBackInvokedCallback
    }

    // ------------------------------------------------------------------ otevírání z jiných aplikací

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private boolean handleIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction()) || intent.getData() == null) return false;
        String scheme = intent.getData().getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme)) return false;
        setIntent(new Intent());
        if (offerInstall(intent.getDataString())) return !tabs.isEmpty();
        Tab t = newTab(intent.getDataString());
        t.external = true;
        switchTo(t);
        tabsOverlay.setVisibility(View.GONE);
        setIntent(new Intent());
        return true;
    }

    // ------------------------------------------------------------------ WebView klienti

    private final class Client extends WebViewClient {
        private final Tab tab;

        Client(Tab tab) {
            this.tab = tab;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            Uri uri = req.getUrl();
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
            switch (scheme) {
                case "http":
                    if (req.isForMainFrame() && httpsUpgrade(view, tab, uri, req.isRedirect())) return true;
                    return req.isForMainFrame() && offerInstall(uri.toString());
                case "https":
                    return req.isForMainFrame() && offerInstall(uri.toString());
                case "about":
                case "data":
                case "blob":
                case "javascript":
                    return false;
                case "intent":
                    openIntentUri(view, uri.toString());
                    return true;
                default:
                    // mailto:, tel:, market:, aplikační odkazy …
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
                    } catch (ActivityNotFoundException e) {
                        Toast.makeText(BrowserActivity.this, "Žádná aplikace neumí otevřít " + scheme + ":", Toast.LENGTH_SHORT).show();
                    }
                    return true;
            }
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            String newHost = url == null ? null : Uri.parse(url).getHost();
            if (newHost != null && !newHost.equals(tab.pageHost)) {
                int z = Prefs.zoomFor(BrowserActivity.this, newHost);
                if (view.getSettings().getTextZoom() != z) view.getSettings().setTextZoom(z);
            }
            tab.pageHost = newHost;
            tab.blocked.set(0);
            tab.blockedLog.clear();
            if (tab == current) {
                progress.setVisibility(HOME.equals(url) ? View.GONE : View.VISIBLE);
                updateHome();
                showBar();
                showUrl();
            }
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            if (req.isForMainFrame()) return null;
            Uri u = req.getUrl();
            String scheme = u.getScheme();
            if (!"http".equals(scheme) && !"https".equals(scheme) && !"ws".equals(scheme) && !"wss".equals(scheme)) return null;
            FilterEngine.Verdict v = filters.match(u.toString(), u.getHost(), tab.pageHost, requestType(req), req.getMethod());
            if (!v.block) return null;
            tab.blocked.incrementAndGet();
            if (tab.blockedLog.size() < 300) tab.blockedLog.add((v.redirect != null ? "↪ " : "✕ ") + u);
            byte[] body = v.redirect != null ? filters.redirect(v.redirect) : null;
            String mime = body != null ? Scriptlets.mimeFor(v.redirect) : "text/plain";
            WebResourceResponse r = new WebResourceResponse(mime, "utf-8", new ByteArrayInputStream(body != null ? body : new byte[0]));
            if (body == null) r.setStatusCodeAndReasonPhrase(204, "No Content");
            return r;
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            inject(view, url, true);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            inject(view, url, true);    // kdyby commit nepřišel; skripty se dvakrát nespustí
            inject(view, url, false);
            if (!tab.priv) history.setTitle(url, view.getTitle());
            if (tab == current) {
                progress.setVisibility(View.GONE);
                showUrl();
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest req, android.webkit.WebResourceError err) {
            if (!req.isForMainFrame()) return;
            String host = req.getUrl().getHost();
            if ("https".equals(req.getUrl().getScheme()) && host != null && host.equals(tab.upgradedHost)) {
                tab.upgradedHost = null;
                askHttp(tab, req.getUrl());
            }
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            if (!isReload && url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                if (prefHistory && !tab.priv) history.visit(url, view.getTitle());
            }
            if (tab == current) showUrl();
        }
    }

    // ------------------------------------------------------------------ jen HTTPS

    /** Weby, kde uživatel v tomhle spuštění povolil nezabezpečené http. */
    private final java.util.Set<String> httpAllowed = new java.util.HashSet<>();

    /** Adresu http převede na https (když je zapnuté „Jen HTTPS“). Vrací true, pokud přesměrovala. */
    private boolean httpsUpgrade(WebView view, Tab tab, Uri uri, boolean redirect) {
        if (!Prefs.httpsOnly(this)) return false;
        String host = uri.getHost();
        if (host == null || httpAllowed.contains(host) || isLocal(host)) return false;
        if (redirect && host.equals(tab.upgradedHost)) {
            // web sám přesměroval https zpátky na http → https neumí
            tab.upgradedHost = null;
            askHttp(tab, uri);
            return true;
        }
        tab.upgradedHost = host;
        view.loadUrl(uri.buildUpon().scheme("https").build().toString());
        return true;
    }

    private static boolean isLocal(String host) {
        return host.equals("localhost") || host.endsWith(".local") || host.matches("^(10|127|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\..*");
    }

    private void askHttp(Tab tab, Uri uri) {
        String host = uri.getHost();
        Uri http = uri.buildUpon().scheme("http").build();
        new android.app.AlertDialog.Builder(this)
                .setTitle("Web neumí zabezpečené spojení")
                .setMessage(host + " nejde otevřít přes HTTPS. Přes nezabezpečené HTTP může kdokoli po cestě vidět a měnit, co si čteš i co odesíláš.")
                .setPositiveButton("Otevřít přes HTTP", (d, w) -> {
                    httpAllowed.add(host);
                    tab.web.loadUrl(http.toString());
                })
                .setNegativeButton("Zpět", (d, w) -> {
                    if (tab.web.canGoBack()) tab.web.goBack();
                })
                .show();
    }

    // ------------------------------------------------------------------ obnovit tažením dolů

    private float pullStartY = -1;
    private View pullIcon;
    /** Stav pro aktuální dotyk: 0 = zjišťuje se, 1 = smí se táhnout, -1 = ne (stránka není nahoře). */
    private int pullAllowed;
    private int pullToken;

    /** Je pod prstem posunutý vnitřní blok, nebo celá stránka? (souřadnice v px obrazovky) */
    private static final String PULL_CHECK = "(function(x,y){var r=window.devicePixelRatio||1;"
            + "var e=document.elementFromPoint(x/r,y/r);"
            + "while(e&&e!==document.body&&e!==document.documentElement){var s=getComputedStyle(e);"
            + "if(/(auto|scroll|overlay)/.test(s.overflowY)&&e.scrollHeight>e.clientHeight+1&&e.scrollTop>0)return 1;e=e.parentElement;}"
            + "var se=document.scrollingElement||document.documentElement;return (se&&se.scrollTop>0)||window.scrollY>0?1:0;})";

    private boolean onWebTouch(View v, MotionEvent ev) {
        if (!(v instanceof PWebView) || !Prefs.pullRefresh(this)) return false;
        PWebView w = (PWebView) v;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                pullStartY = -1;
                pullAllowed = -1;
                if (w.getScrollY() > 0 || ev.getPointerCount() > 1) break;
                pullStartY = ev.getY();
                pullAllowed = 0;
                int token = ++pullToken;
                w.evaluateJavascript(PULL_CHECK + "(" + (int) ev.getX() + "," + (int) ev.getY() + ")", r -> {
                    if (token == pullToken && pullAllowed == 0) pullAllowed = "0".equals(r) ? 1 : -1;
                });
                break;
            }
            case MotionEvent.ACTION_POINTER_DOWN:
                pullAllowed = -1;
                showPull(0);
                break;
            case MotionEvent.ACTION_MOVE: {
                if (pullStartY < 0) break;
                float dy = ev.getY() - pullStartY;
                if (w.getScrollY() > 0 || dy < -dp(8)) {
                    // stránka se posunula nebo jde prst nahoru – tohle není obnovení
                    pullStartY = -1;
                    showPull(0);
                    break;
                }
                showPull(pullAllowed == 1 && dy > 0 ? dy : 0);
                break;
            }
            case MotionEvent.ACTION_UP:
                if (pullAllowed == 1 && pullIcon != null && pullIcon.getVisibility() == View.VISIBLE
                        && pullIcon.getTranslationY() >= dp(70) - dp(44)) {
                    w.reload();
                    pullIcon.animate().rotationBy(360).setDuration(500).withEndAction(() -> showPull(0));
                } else {
                    showPull(0);
                }
                pullStartY = -1;
                break;
            case MotionEvent.ACTION_CANCEL:
                pullStartY = -1;
                showPull(0);
                break;
        }
        return false;
    }

    private void showPull(float dy) {
        if (pullIcon == null) {
            ImageView iv = new ImageView(this);
            iv.setImageResource(R.drawable.ic_refresh);
            iv.setColorFilter(Ui.ACCENT_LIGHT);
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setBackground(Ui.round(0xFF1E2026, dp(22)));
            iv.setElevation(dp(6));
            iv.setVisibility(View.GONE);
            webHolder.addView(iv, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
            pullIcon = iv;
        }
        float t = Math.min(dy * 0.5f, dp(90));
        if (t <= dp(4)) {
            pullIcon.setVisibility(View.GONE);
            pullIcon.setTranslationY(0);
            return;
        }
        pullIcon.setVisibility(View.VISIBLE);
        pullIcon.setTranslationY(t - dp(44));
        pullIcon.setRotation(t * 3);
        pullIcon.setAlpha(Math.min(1f, t / dp(70)));
    }

    // ------------------------------------------------------------------ mazání při ukončení

    private void quitApp() {
        boolean tabsToo = Prefs.clear(this, Prefs.CLEAR_TABS);
        if (Prefs.clear(this, Prefs.CLEAR_HISTORY)) history.clear();
        if (Prefs.clear(this, Prefs.CLEAR_COOKIES)) {
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
            android.webkit.WebStorage.getInstance().deleteAllData();
        }
        if (Prefs.clear(this, Prefs.CLEAR_CACHE) && current != null) current.web.clearCache(true);
        if (tabsToo) prefs.edit().remove("tabs").remove("current").apply();
        else saveSession();
        quitting = true;
        finishAndRemoveTask();
    }

    private boolean quitting;

    // ------------------------------------------------------------------ velikost písma po webech

    private void askZoom() {
        Tab t = current;
        String host = t.pageHost;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        TextView val = Ui.text(this, "", 16, Ui.TEXT);
        box.addView(val);
        android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(15);    // 50 … 200 % po 10
        int cur = t.web.getSettings().getTextZoom();
        bar.setProgress(Math.max(0, Math.min(15, (cur - 50) / 10)));
        bar.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
        bar.setThumbTintList(ColorStateList.valueOf(Ui.ACCENT_LIGHT));
        val.setText("Písmo: " + cur + " %");
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar sb, int p, boolean user) {
                int z = 50 + p * 10;
                val.setText("Písmo: " + z + " %");
                t.web.getSettings().setTextZoom(z);
            }

            @Override
            public void onStartTrackingTouch(android.widget.SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(android.widget.SeekBar sb) {
            }
        });
        box.addView(bar);
        new android.app.AlertDialog.Builder(this)
                .setTitle(host != null ? displayUrl(host) : "Velikost písma")
                .setView(box)
                .setPositiveButton("Pamatovat pro web", (d, w) -> {
                    if (!t.priv) Prefs.setZoomFor(this, host, t.web.getSettings().getTextZoom());
                })
                .setNeutralButton("Výchozí", (d, w) -> {
                    Prefs.setZoomFor(this, host, Prefs.textZoom(this));
                    t.web.getSettings().setTextZoom(Prefs.textZoom(this));
                })
                .setNegativeButton("Jen teď", null)
                .show();
    }

    /** Typ zdroje pro pravidla $script, $image … – podle hlaviček a přípony. */
    private static int requestType(WebResourceRequest req) {
        java.util.Map<String, String> h = req.getRequestHeaders();
        String dest = null, accept = null;
        if (h != null) {
            for (java.util.Map.Entry<String, String> e : h.entrySet()) {
                if (e.getKey() == null) continue;
                if (e.getKey().equalsIgnoreCase("Sec-Fetch-Dest")) dest = e.getValue();
                else if (e.getKey().equalsIgnoreCase("Accept")) accept = e.getValue();
            }
        }
        if (dest != null) {
            switch (dest) {
                case "script":
                case "worker":
                case "sharedworker":
                case "serviceworker":
                    return FilterEngine.SCRIPT;
                case "image":
                    return FilterEngine.IMAGE;
                case "style":
                    return FilterEngine.STYLESHEET;
                case "font":
                    return FilterEngine.FONT;
                case "iframe":
                case "frame":
                    return FilterEngine.SUBDOCUMENT;
                case "audio":
                case "video":
                case "track":
                    return FilterEngine.MEDIA;
                case "object":
                case "embed":
                    return FilterEngine.OBJECT;
                case "empty":
                    return FilterEngine.XHR | FilterEngine.OTHER;
            }
        }
        String path = req.getUrl().getPath();
        path = path == null ? "" : path.toLowerCase(java.util.Locale.ROOT);
        String scheme = req.getUrl().getScheme();
        if ("ws".equals(scheme) || "wss".equals(scheme)) return FilterEngine.WEBSOCKET;
        if (path.endsWith(".js") || path.endsWith(".mjs")) return FilterEngine.SCRIPT;
        if (path.endsWith(".css")) return FilterEngine.STYLESHEET;
        if (path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".gif")
                || path.endsWith(".webp") || path.endsWith(".svg") || path.endsWith(".ico") || path.endsWith(".avif")) {
            return FilterEngine.IMAGE;
        }
        if (path.endsWith(".woff") || path.endsWith(".woff2") || path.endsWith(".ttf") || path.endsWith(".otf")) return FilterEngine.FONT;
        if (path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mp3") || path.endsWith(".m3u8")
                || path.endsWith(".ts") || path.endsWith(".m4s")) {
            return FilterEngine.MEDIA;
        }
        if (accept != null) {
            if (accept.startsWith("text/css")) return FilterEngine.STYLESHEET;
            if (accept.startsWith("image/")) return FilterEngine.IMAGE;
            if (accept.startsWith("text/html")) return FilterEngine.SUBDOCUMENT;
        }
        return FilterEngine.UNKNOWN;
    }

    private void openIntentUri(WebView view, String s) {
        try {
            Intent i = Intent.parseUri(s, Intent.URI_INTENT_SCHEME);
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            i.setComponent(null);
            i.setSelector(null);
            try {
                startActivity(i);
            } catch (ActivityNotFoundException e) {
                String fallback = i.getStringExtra("browser_fallback_url");
                if (fallback != null && (fallback.startsWith("http://") || fallback.startsWith("https://"))) {
                    view.loadUrl(fallback);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private final class Chrome extends WebChromeClient {
        private final Tab tab;

        Chrome(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onProgressChanged(WebView view, int p) {
            if (tab != current) return;
            progress.setProgress(p);
            progress.setVisibility(p < 100 && !isHome(tab) ? View.VISIBLE : View.GONE);
        }

        @Override
        public void onReceivedTitle(WebView view, String title) {
            history.setTitle(view.getUrl(), title);
        }

        @Override
        public void onReceivedIcon(WebView view, Bitmap icon) {
            String host = tab.pageHost;
            if (host != null && icon != null && !tab.priv) {
                Bitmap copy = icon.copy(Bitmap.Config.ARGB_8888, false);
                iconSaver.execute(() -> Bookmarks.get(BrowserActivity.this).saveIcon(host, copy));
            }
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
            if (!isUserGesture && !Prefs.popups(BrowserActivity.this)) return false;   // vyskakovací okna bez kliknutí blokujeme
            Tab t = newTab(null, tab.priv);
            t.parent = tab;
            t.desktop = tab.desktop;
            t.web.getSettings().setUserAgentString(tab.desktop ? desktopUa : mobileUa);
            WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
            transport.setWebView(t.web);
            resultMsg.sendToTarget();
            switchTo(t);
            return true;
        }

        @Override
        public void onCloseWindow(WebView window) {
            for (Tab t : tabs) {
                if (t.web == window) {
                    closeTab(t);
                    return;
                }
            }
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) {
                callback.onCustomViewHidden();
                return;
            }
            customView = view;
            customCallback = callback;
            fullscreen.addView(view, new FrameLayout.LayoutParams(-1, -1));
            fullscreen.setVisibility(View.VISIBLE);
            setSystemBarsHidden(true);
        }

        @Override
        public void onHideCustomView() {
            hideCustomView();
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = cb;
            try {
                startActivityForResult(params.createIntent(), REQ_FILE);
            } catch (ActivityNotFoundException e) {
                fileCallback = null;
                return false;
            }
            return true;
        }

        @Override
        public void onPermissionRequest(PermissionRequest request) {
            request.deny();   // kamera / mikrofon zatím ne
        }

        @Override
        public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
            callback.invoke(origin, false, false);
        }
    }

    private void hideCustomView() {
        if (customView == null) return;
        fullscreen.removeView(customView);
        fullscreen.setVisibility(View.GONE);
        customView = null;
        if (customCallback != null) customCallback.onCustomViewHidden();
        customCallback = null;
        setSystemBarsHidden(false);
    }

    @SuppressWarnings("deprecation")
    private void setSystemBarsHidden(boolean hide) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            if (hide) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.systemBars());
            } else {
                c.show(WindowInsets.Type.systemBars());
            }
        } else {
            frame.setSystemUiVisibility(hide
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    : 0);
        }
    }

    // ------------------------------------------------------------------ stahování

    private void download(String url, String ua, String disposition, String mime) {
        download(url, ua, disposition, mime, null);
    }

    private void download(String url, String ua, String disposition, String mime, String fileName) {
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            Toast.makeText(this, "Tenhle typ stahování zatím neumím", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            String name = fileName != null ? fileName : URLUtil.guessFileName(url, disposition, mime);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            r.setMimeType(mime);
            r.addRequestHeader("User-Agent", ua);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) r.addRequestHeader("Cookie", cookie);
            r.setTitle(name);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            if (Build.VERSION.SDK_INT >= 29) {
                r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            } else {
                // na Androidu 8–9 by veřejná složka chtěla oprávnění k úložišti
                r.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, name);
            }
            long id = ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
            DownloadsActivity.remember(this, id);
            Toast.makeText(this, "Stahuji " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Stažení se nepovedlo", Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ výsledky z jiných obrazovek

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FILE) {
            if (fileCallback != null) fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCallback = null;
        } else if ((req == REQ_HISTORY || req == REQ_BOOKMARKS) && res == RESULT_OK && data != null) {
            String url = data.getStringExtra(HistoryActivity.EXTRA_URL);
            if (url == null) return;
            if (data.getBooleanExtra(HistoryActivity.EXTRA_NEW_TAB, false)) {
                switchTo(newTab(url));
            } else {
                current.web.loadUrl(url);
            }
        }
    }

    // ------------------------------------------------------------------ user agent

    private void initUserAgents() {
        String def = WebSettings.getDefaultUserAgent(this);
        // „; wv“ a „Version/4.0“ prozrazují WebView – kvůli nim některé weby (Google přihlášení) odmítají
        mobileUa = def.replace("; wv)", ")").replace("Version/4.0 ", "");
        String chrome = "Chrome/130.0.0.0";
        Matcher m = Pattern.compile("Chrome/[\\d.]+").matcher(def);
        if (m.find()) chrome = m.group();
        desktopUa = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " + chrome + " Safari/537.36";
    }

    // ------------------------------------------------------------------ životní cyklus a uložení panelů

    @Override
    protected void onPause() {
        super.onPause();
        saveSession();
        CookieManager.getInstance().flush();
        if (current != null) current.web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (current != null) current.web.onResume();
        for (Tab t : tabs) syncScripts(t);   // po návratu z obrazovky Rozšíření
        loadPrefs();                         // po návratu z Nastavení
        updateHome();                        // po návratu z Oblíbených
        for (Tab t : tabs) applySettings(t);
    }

    @Override
    protected void onDestroy() {
        boolean hadPriv = false;
        for (Tab t : tabs) {
            if (t.priv) hadPriv = true;
            t.web.destroy();
        }
        tabs.clear();
        if (hadPriv) dropPrivateProfile();
        super.onDestroy();
    }

    private void saveSession() {
        StringBuilder sb = new StringBuilder();
        int cur = 0;
        int n = 0;
        for (Tab t : tabs) {
            if (t.priv) continue;
            String u = t.url();
            if (u == null || u.isEmpty()) u = HOME;
            if (t == current) cur = n;
            if (n++ > 0) sb.append('\n');
            sb.append(u);
        }
        prefs.edit().putString("tabs", sb.toString()).putInt("current", cur).apply();
    }

    private void restoreSession() {
        String saved = prefs.getString("tabs", "");
        if (saved.isEmpty()) return;
        String[] urls = saved.split("\n");
        int cur = prefs.getInt("current", 0);
        Tab sel = null;
        for (int i = 0; i < urls.length; i++) {
            Tab t = newTab(null);
            t.pending = urls[i];
            if (i == cur) sel = t;
        }
        if (sel == null && !tabs.isEmpty()) sel = tabs.get(tabs.size() - 1);
        if (sel != null) switchTo(sel);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
