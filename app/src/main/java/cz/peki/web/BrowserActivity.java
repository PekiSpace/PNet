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
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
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
import android.widget.PopupMenu;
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
        ScriptHandler keyScript;    // vlastní WebAuthn (bezpečnostní klíč)
        int filterVersion = -1;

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
    private WebAuthn webAuthn;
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
        webAuthn = new WebAuthn(this);
        extensions.updateIfOld();
        initUserAgents();
        buildUi();

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }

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
                .setTitle("PekiWeb minule spadl")
                .setView(sv)
                .setPositiveButton("Kopírovat", (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("PekiWeb pád", report));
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

        tabsButton = Ui.text(this, "1", 13, Ui.TEXT);
        tabsButton.setGravity(Gravity.CENTER);
        GradientDrawable box = new GradientDrawable();
        box.setCornerRadius(dp(5));
        box.setStroke(dp(2), Ui.TEXT);
        tabsButton.setBackground(box);
        tabsButton.setOnClickListener(v -> showTabs());
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(24), dp(24));
        tlp.leftMargin = dp(14);
        tlp.rightMargin = dp(6);
        toolbar.addView(tabsButton, tlp);

        TextView menu = Ui.iconButton(this, "⋮", null);
        menu.setOnClickListener(v -> showMenu(v));
        toolbar.addView(menu);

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
        Tab t = new Tab();
        WebView w = new WebView(this);
        t.web = w;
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
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            // bezpečnostní klíč: původ stránky (origin) dodává WebView, stránka ho nemůže podvrhnout
            WebViewCompat.addWebMessageListener(w, "PekiKey", java.util.Collections.singleton("*"),
                    (view, message, origin, isMainFrame, reply) -> {
                        if (message.getData() != null && Prefs.webauthn(this)) {
                            webAuthn.onMessage(message.getData(), origin.toString(), isMainFrame, reply::postMessage);
                        }
                    });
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
    }

    private void updateTabCount() {
        int n = tabs.size();
        tabsButton.setText(n > 99 ? ":D" : String.valueOf(n));
    }

    private void showTabs() {
        hideKeyboard();
        tabsOverlay.removeAllViews();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        tabsOverlay.addView(col, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(8), dp(4), dp(8));
        TextView title = Ui.text(this, "Panely (" + tabs.size() + ")", 20, Ui.TEXT);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView closeAll = Ui.text(this, "Zavřít vše", 14, Ui.WARN);
        closeAll.setPadding(dp(12), dp(10), dp(12), dp(10));
        closeAll.setOnClickListener(v -> {
            for (Tab t : new ArrayList<>(tabs)) closeTab(t);
            tabsOverlay.setVisibility(View.GONE);
            focusUrl();
        });
        head.addView(closeAll);
        head.addView(Ui.iconButton(this, "✕", v -> tabsOverlay.setVisibility(View.GONE)));
        col.addView(head);

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), 0, dp(12), dp(12));
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        for (Tab t : tabs) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(10), dp(4), dp(10));
            row.setBackground(Ui.round(t == current ? Ui.CARD_HI : Ui.CARD, dp(14)));
            if (t == current) ((GradientDrawable) row.getBackground()).setStroke(dp(2), Ui.ACCENT);

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(Ui.line(this, tabTitle(t), 15, Ui.TEXT));
            texts.addView(Ui.line(this, isHome(t) ? "" : displayUrl(t.url()), 12, Ui.TEXT_DIM));
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            row.addView(Ui.iconButton(this, "✕", v -> {
                closeTab(t);
                showTabs();
            }));
            row.setOnClickListener(v -> {
                switchTo(t);
                tabsOverlay.setVisibility(View.GONE);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            list.addView(row, lp);
        }

        TextView add = Ui.text(this, "+  Nový panel", 16, Ui.TEXT);
        add.setGravity(Gravity.CENTER);
        add.setPadding(0, dp(14), 0, dp(14));
        add.setBackground(Ui.round(Ui.ACCENT, dp(24)));
        add.setOnClickListener(v -> {
            switchTo(newTab(HOME));
            tabsOverlay.setVisibility(View.GONE);
            focusUrl();
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.setMargins(dp(16), dp(8), dp(16), dp(16));
        col.addView(add, alp);

        tabsOverlay.setVisibility(View.VISIBLE);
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
        s.setTextZoom(Prefs.textZoom(this));
        CookieManager.getInstance().setAcceptThirdPartyCookies(t.web, Prefs.thirdPartyCookies(this));
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, Prefs.darkWeb(this));
        }
        // WebAuthn ve WebView vypnutý: Credential Manager cizí weby běžnému prohlížeči nepustí (SecurityException).
        // Místo něj vlastní implementace – assets/webauthn.js + WebAuthn.java (klíč přes NFC/USB).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)
                && androidx.webkit.WebSettingsCompat.getWebAuthenticationSupport(s) != androidx.webkit.WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_NONE) {
            androidx.webkit.WebSettingsCompat.setWebAuthenticationSupport(s, androidx.webkit.WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_NONE);
        }
        boolean key = Prefs.webauthn(this) && DOC_START && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER);
        if (key && t.keyScript == null) {
            t.keyScript = WebViewCompat.addDocumentStartJavaScript(t.web, webAuthn.polyfill(), java.util.Collections.singleton("*"));
        } else if (!key && t.keyScript != null) {
            t.keyScript.remove();
            t.keyScript = null;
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

    private void showMenu(View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);
        Menu m = pm.getMenu();
        m.add(0, 1, 0, "Vpřed").setEnabled(current.web.canGoForward());
        m.add(0, 2, 0, "Obnovit");
        m.add(0, 3, 0, "Nový panel");
        m.add(0, 4, 0, "Historie");
        m.add(0, 5, 0, "Najít na stránce");
        m.add(0, 6, 0, "Verze pro počítač").setCheckable(true).setChecked(current.desktop);
        m.add(0, 7, 0, "Sdílet");
        m.add(0, 8, 0, "Otevřít v jiné aplikaci");
        m.add(0, 9, 0, "Zavřít panel");
        String host = current.pageHost;
        if (filters.isEnabled() && host != null && !isHome(current)) {
            m.add(0, 10, 0, "Blokovat na " + displayUrl(host) + " (" + current.blocked.get() + ")")
                    .setCheckable(true).setChecked(!filters.isSiteOff(host));
        }
        if (filters.isEnabled() && host != null && !isHome(current)) m.add(0, 13, 0, "Zablokované požadavky");
        if (!isHome(current) && Prefs.autofill(this)) m.add(0, 14, 0, "Vyplnit přihlášení");
        m.add(0, 11, 0, "Nastavení");
        pm.setOnMenuItemClickListener(this::onMenu);
        pm.show();
    }

    private boolean onMenu(MenuItem item) {
        String url = current.url();
        switch (item.getItemId()) {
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
        }
        return false;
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
            tab.pageHost = url == null ? null : Uri.parse(url).getHost();
            tab.blocked.set(0);
            tab.blockedLog.clear();
            if (tab == current) {
                progress.setVisibility(HOME.equals(url) ? View.GONE : View.VISIBLE);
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
            history.setTitle(url, view.getTitle());
            if (tab == current) {
                progress.setVisibility(View.GONE);
                showUrl();
            }
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            if (!isReload && url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                if (prefHistory) history.visit(url, view.getTitle());
            }
            if (tab == current) showUrl();
        }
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
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
            if (!isUserGesture && !Prefs.popups(BrowserActivity.this)) return false;   // vyskakovací okna bez kliknutí blokujeme
            Tab t = newTab(null);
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
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            Toast.makeText(this, "Tenhle typ stahování zatím neumím", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            String name = URLUtil.guessFileName(url, disposition, mime);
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
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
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
        } else if (req == REQ_HISTORY && res == RESULT_OK && data != null) {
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
        webAuthn.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (current != null) current.web.onResume();
        for (Tab t : tabs) syncScripts(t);   // po návratu z obrazovky Rozšíření
        webAuthn.onResume();
        loadPrefs();                         // po návratu z Nastavení
        for (Tab t : tabs) applySettings(t);
    }

    @Override
    protected void onDestroy() {
        for (Tab t : tabs) t.web.destroy();
        tabs.clear();
        super.onDestroy();
    }

    private void saveSession() {
        StringBuilder sb = new StringBuilder();
        int cur = 0;
        int n = 0;
        for (Tab t : tabs) {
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
