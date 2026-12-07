package cz.peki.lite;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.MimeTypeMap;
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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.ScriptHandler;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** PNet Lite – prohlížeč nad systémovým WebView. Vzhled a ovládání jako PNet. */
public class MainActivity extends Activity {
    private static final String HOME = "about:blank";
    private static final int REQ_FILE = 1;
    private static final int REQ_PERM = 2;
    private static final int REQ_QR = 3;
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Set<String> X_ORIGINS = new HashSet<>(java.util.Arrays.asList(
            "https://x.com", "https://*.x.com", "https://twitter.com", "https://*.twitter.com"));

    /** Jeden panel = jeden WebView. */
    private final class Tab {
        WebView web;
        String url = HOME;
        String title = "";
        volatile String pageUrl = HOME;    // čte se i z vlákna WebView (blokování)
        int progress = 100;
        boolean desktop, external, fromHome, pending;   // pending = obnovený panel, načte se až při zobrazení
        Tab parent;
        ScriptHandler xads, filters, logins;
        /** Jméno z kroku přihlášení bez hesla (Google …) – použije se, když heslo přijde bez jména. */
        volatile String lastUser;
        volatile long lastUserAt;
        Bitmap thumb;
        /** Naposledy zablokované adresy a proč – podle nich se schovají prázdné obrázky a rámce po reklamách. */
        final java.util.LinkedHashMap<String, String> blocked = new java.util.LinkedHashMap<String, String>() {
            @Override
            protected boolean removeEldestEntry(java.util.Map.Entry<String, String> e) {
                return size() > 400;
            }
        };
        /** Obecná pravidla s výjimkou na aktuálním webu (počítá se jednou za stránku). */
        volatile String cosHost;
        volatile java.util.Set<String> cosOff;

        boolean home() {
            return HOME.equals(url);
        }
    }

    private final List<Tab> tabs = new ArrayList<>();
    private Tab current;
    private final Handler main = new Handler(Looper.getMainLooper());

    private FrameLayout frame, webHolder, fullHolder;
    private LinearLayout bottomBar, toolbar, suggestBox, findBar;
    private ScrollView homeView;
    private EditText urlField, findField;
    private TextView tabsCount, findCount;
    private ProgressBar progress;
    private ImageView navBack, navShield;

    private String barMode = "auto";
    private boolean barHidden, imeUp, mediaView, fullScreen;
    private int scrollAcc;
    private boolean barDragged;
    private int imeHeight;
    private View customView;
    private WebChromeClient.CustomViewCallback customCallback;
    private ValueCallback<Uri[]> fileCallback;
    private Dialog popup;
    private String xadsScript, pickerScript;
    private ImageView qrButton, pullIcon;
    private AlertDialog permDialog;
    private Runnable afterPerm;     // co udělat po systémovém dotazu na oprávnění
    private FrameLayout tabsOverlay;
    private float swipeDownX, swipeDownY;
    private boolean swiping;

    // ------------------------------------------------------------------ start

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Sites.repairHidden(this);
        // filtry uBlocku: načíst stažené, jednou denně stáhnout nové
        Filters.get(this).start(null);
        WebView.setWebContentsDebuggingEnabled(false);
        buildUi();
        loadPrefs();
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }
        boolean restored = restoreTabs();
        if (!handleIntent(getIntent()) && !restored) switchTo(newTab(HOME));
    }

    // ------------------------------------------------------------------ obnovení panelů po restartu

    private java.io.File tabsFile() {
        return new java.io.File(getFilesDir(), "tabs.json");
    }

    private void saveTabs() {
        if (!Prefs.restoreTabs(this)) {
            tabsFile().delete();
            return;
        }
        try {
            org.json.JSONArray a = new org.json.JSONArray();
            for (Tab t : tabs) {
                if (t.url == null || t.url.isEmpty()) continue;
                a.put(new org.json.JSONObject().put("url", t.url).put("title", t.title).put("desktop", t.desktop)
                        .put("current", t == current));
            }
            java.nio.file.Files.write(tabsFile().toPath(), a.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    /** Panely z minula – stránky se načtou až při zobrazení panelu. */
    private boolean restoreTabs() {
        if (!Prefs.restoreTabs(this) || !tabsFile().exists()) return false;
        try {
            org.json.JSONArray a = new org.json.JSONArray(new String(java.nio.file.Files.readAllBytes(tabsFile().toPath()), StandardCharsets.UTF_8));
            Tab cur = null;
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                Tab t = new Tab();
                t.url = o.optString("url", HOME);
                t.title = o.optString("title");
                t.desktop = o.optBoolean("desktop");
                t.web = makeWeb(t);
                t.pending = !t.home();
                tabs.add(t);
                if (o.optBoolean("current")) cur = t;
            }
            if (tabs.isEmpty()) return false;
            switchTo(cur != null ? cur : tabs.get(tabs.size() - 1));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadPrefs();
        for (Tab t : tabs) if (t.web != null) t.web.onResume();
        updateHome();
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveTabs();
        for (Tab t : tabs) if (t.web != null && t != current) t.web.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onStart() {
        super.onStart();
        Vault.onStart(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        Vault.onStop(this);
    }

    @Override
    protected void onDestroy() {
        for (Tab t : tabs) if (t.web != null) t.web.destroy();
        super.onDestroy();
    }

    private void loadPrefs() {
        barMode = Prefs.barMode(this);
        if ("fixed".equals(barMode)) showBar();
        layoutWeb();
        CookieManager.getInstance().setAcceptCookie(true);
        for (Tab t : tabs) applySettings(t);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        frame = new FrameLayout(this);
        frame.setBackgroundColor(Ui.RAL7015);

        webHolder = new FrameLayout(this);
        webHolder.setBackgroundColor(0xFFFFFFFF);
        frame.addView(webHolder, new FrameLayout.LayoutParams(-1, -1));

        homeView = new ScrollView(this);
        homeView.setBackgroundColor(Ui.RAL7015);
        homeView.setFillViewport(true);
        homeView.setClipToPadding(false);
        homeView.setVisibility(View.GONE);
        webHolder.addView(homeView, new FrameLayout.LayoutParams(-1, -1));

        // lišta úplně dole (jako Quetta): stránka končí nad ní, při rolování zajíždí s prstem
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setBackgroundColor(Ui.RAL7015);
        bottomBar.setClickable(true);
        frame.addView(bottomBar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        bottomBar.animate().setUpdateListener(a -> layoutWeb());

        suggestBox = new LinearLayout(this);
        suggestBox.setOrientation(LinearLayout.VERTICAL);
        suggestBox.setBackground(Ui.edged(this, Ui.RAL7021, dp(18)));
        suggestBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(dp(8), dp(8), dp(8), 0);
        bottomBar.addView(suggestBox, slp);

        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        toolbar.setPadding(dp(8), dp(6), dp(8), dp(6));
        bottomBar.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout unit = new LinearLayout(this);
        unit.setOrientation(LinearLayout.VERTICAL);
        unit.setBackground(Ui.edged(this, Ui.RAL7021, dp(26)));
        toolbar.addView(unit, new LinearLayout.LayoutParams(-1, -2));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(Ui.TEXT));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x00000000));
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp0 = new LinearLayout.LayoutParams(-1, dp(2));
        plp0.setMargins(dp(20), dp(2), dp(20), -dp(2));
        unit.addView(progress, plp0);

        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        urlRow.setPadding(dp(4), 0, dp(4), 0);
        unit.addView(urlRow, new LinearLayout.LayoutParams(-1, dp(52)));

        navBack = new ImageView(this);
        navBack.setImageResource(R.drawable.ic_arrow_back);
        navBack.setColorFilter(Ui.TEXT);
        navBack.setScaleType(ImageView.ScaleType.CENTER);
        navBack.setContentDescription("Zpět");
        navBack.setOnClickListener(v -> handleBack());
        urlRow.addView(navBack, new LinearLayout.LayoutParams(dp(48), dp(48)));

        // štít = nastavení webu (písmo, blokování, schované prvky…)
        navShield = new ImageView(this);
        navShield.setImageResource(R.drawable.ic_shield);
        navShield.setContentDescription("Nastavení webu");
        navShield.setColorFilter(Ui.TEXT);
        navShield.setScaleType(ImageView.ScaleType.CENTER);
        navShield.setOnClickListener(v -> {
            if (current == null || current.home()) return;
            String host = Uri.parse(current.url).getHost();
            if (host != null) siteSettings(current, host);
        });
        urlRow.addView(navShield, new LinearLayout.LayoutParams(dp(44), dp(48)));

        urlField = new EditText(this);
        urlField.setSingleLine(true);
        urlField.setTextSize(17);
        urlField.setTextColor(Ui.TEXT);
        urlField.setHintTextColor(Ui.TEXT_DIM);
        urlField.setHint("Hledat nebo zadat adresu");
        urlField.setGravity(Gravity.CENTER);
        urlField.setSelectAllOnFocus(true);
        urlField.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        urlField.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        GradientDrawable ub = Ui.round(0xFF24272A, dp(20));
        ub.setStroke(Math.max(1, dp(1)), Ui.FRAME_DIM);
        urlField.setBackground(null);
        urlField.setPadding(dp(8), dp(10), dp(8), dp(10));
        urlField.setOnEditorActionListener((v, id, ev) -> {
            go(urlField.getText().toString());
            return true;
        });
        urlField.setOnFocusChangeListener((v, has) -> {
            if (qrButton != null) qrButton.setVisibility(has ? View.VISIBLE : View.GONE);
            navBack.setVisibility(has ? View.GONE : View.VISIBLE);
            navShield.setVisibility(has ? View.GONE : View.VISIBLE);
            urlField.setGravity(has ? Gravity.CENTER_VERTICAL | Gravity.START : Gravity.CENTER);
            urlField.setBackground(has ? ub : null);
            urlField.setPadding(dp(has ? 16 : 8), dp(10), dp(has ? 16 : 8), dp(10));
            if (has) {
                urlField.setText(current == null || current.home() ? "" : current.url);
                urlField.selectAll();
                showBar();
            } else {
                hideSuggestions();
                showUrl();
            }
            applyBarVisibility();
        });
        urlField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                if (urlField.hasFocus()) suggest(s.toString());
            }
        });
        urlField.setOnTouchListener(this::onUrlTouch);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(0, -2, 1f);
        ulp.setMargins(dp(4), 0, dp(4), 0);
        urlRow.addView(urlField, ulp);
        // čtečka QR kódů – jen při psaní adresy
        qrButton = new ImageView(this);
        qrButton.setImageResource(R.drawable.ic_qr);
        qrButton.setContentDescription("Načíst QR kód");
        qrButton.setColorFilter(Ui.TEXT);
        qrButton.setPadding(dp(10), dp(10), dp(10), dp(10));
        qrButton.setVisibility(View.GONE);
        qrButton.setOnClickListener(v -> startActivityForResult(new Intent(this, QrActivity.class), REQ_QR));
        urlRow.addView(qrButton, new LinearLayout.LayoutParams(dp(44), dp(44)));

        tabsCount = Ui.text(this, "1", 14, Ui.TEXT);
        tabsCount.setGravity(Gravity.CENTER);
        GradientDrawable tc = Ui.round(0x00000000, dp(7));
        tc.setStroke(dp(2), Ui.TEXT);
        tabsCount.setBackground(tc);
        tabsCount.setContentDescription("Panely: 1");
        tabsCount.setOnClickListener(v -> showTabs());
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(28), dp(28));
        tlp.setMargins(dp(8), 0, dp(8), 0);
        urlRow.addView(tabsCount, tlp);

        ImageView menu = new ImageView(this);
        menu.setImageResource(R.drawable.ic_more_vert);
        menu.setColorFilter(Ui.TEXT);
        menu.setPadding(dp(8), dp(8), dp(8), dp(8));
        menu.setContentDescription("Menu");
        menu.setOnClickListener(v -> showMenu());
        urlRow.addView(menu, new LinearLayout.LayoutParams(dp(44), dp(44)));

        // hledání na stránce
        findBar = new LinearLayout(this);
        findBar.setGravity(Gravity.CENTER_VERTICAL);
        findBar.setBackground(Ui.edged(this, Ui.RAL7021, dp(26)));
        findBar.setPadding(dp(6), dp(6), dp(4), dp(6));
        findBar.setVisibility(View.GONE);
        findField = new EditText(this);
        findField.setSingleLine(true);
        findField.setTextSize(15);
        findField.setTextColor(Ui.TEXT);
        findField.setHintTextColor(Ui.TEXT_DIM);
        findField.setHint("Najít na stránce");
        findField.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        findField.setBackground(ub.getConstantState().newDrawable().mutate());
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
        findBar.addView(Ui.iconButton(this, "▲", v -> {
            if (current != null) current.web.findNext(false);
        }));
        findBar.addView(Ui.iconButton(this, "▼", v -> {
            if (current != null) current.web.findNext(true);
        }));
        findBar.addView(Ui.iconButton(this, "✕", v -> closeFind()));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.setMargins(dp(8), dp(6), dp(8), dp(8));
        bottomBar.addView(findBar, flp);
        bottomBar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot) v.post(this::layoutWeb);
        });

        // přehled panelů
        tabsOverlay = new FrameLayout(this);
        tabsOverlay.setBackgroundColor(Ui.RAL7015);
        tabsOverlay.setVisibility(View.GONE);
        tabsOverlay.setClickable(true);
        frame.addView(tabsOverlay, new FrameLayout.LayoutParams(-1, -1));

        // obnovení tažením dolů – kolečko nahoře
        pullIcon = new ImageView(this);
        pullIcon.setImageResource(R.drawable.ic_refresh);
        pullIcon.setColorFilter(Ui.TEXT);
        pullIcon.setPadding(dp(9), dp(9), dp(9), dp(9));
        pullIcon.setBackground(Ui.edged(this, Ui.RAL7021, dp(22)));
        pullIcon.setAlpha(0f);
        pullIcon.setTranslationY(-dp(60));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        plp.topMargin = dp(8);
        frame.addView(pullIcon, plp);

        // video přes celou obrazovku
        fullHolder = new FrameLayout(this);
        fullHolder.setBackgroundColor(0xFF000000);
        fullHolder.setVisibility(View.GONE);
        frame.addView(fullHolder, new FrameLayout.LayoutParams(-1, -1));

        setContentView(frame);
        // fokus po startu nesmí zůstat v adresním řádku (jinak se lišta neschovává)
        frame.setFocusableInTouchMode(true);
        frame.requestFocus();
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            frame.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
                int top = fullScreen ? 0 : i.top;
                v.setPadding(fullScreen ? 0 : i.left, top, fullScreen ? 0 : i.right, 0);
                bottomBar.setPadding(0, 0, 0, i.bottom);
                tabsOverlay.setPadding(0, 0, 0, i.bottom);
                // s klávesnicí se stránka zkrátí nad ni
                int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
                imeHeight = ime;
                layoutWeb();
                boolean up = ime > 0;
                if (up != imeUp) {
                    imeUp = up;
                    v.post(this::applyBarVisibility);
                }
                return WindowInsets.CONSUMED;
            });
        } else {
            getWindow().setStatusBarColor(Ui.RAL7015);
            getWindow().setNavigationBarColor(Ui.RAL7015);
            getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ panely

    private Tab newTab(String url) {
        Tab t = new Tab();
        t.url = url == null ? HOME : url;
        t.web = makeWeb(t);
        tabs.add(t);
        if (!t.home()) t.web.loadUrl(t.url);
        return t;
    }

    private void switchTo(Tab t) {
        if (t == null) return;
        if (current != null && current != t) {
            captureThumb(current);
            current.web.onPause();
            webHolder.removeView(current.web);
        }
        current = t;
        hideFillChip();
        if (t.web.getParent() == null) webHolder.addView(t.web, 0, new FrameLayout.LayoutParams(-1, -1));
        t.web.onResume();
        if (t.pending) {
            t.pending = false;
            t.web.loadUrl(t.url);
        }
        closeFind();
        mediaView = isMediaUrl(t.url);
        applyBarVisibility();
        barHidden = true;
        showBar();
        showUrl();
        updateHome();
        updateNav();
        tabsCount.setText(String.valueOf(tabs.size()));
        tabsCount.setContentDescription("Panely: " + tabs.size());
        progress.setVisibility(t.progress < 100 && !t.home() ? View.VISIBLE : View.GONE);
    }

    private void closeTab(Tab t) {
        if (t == null) return;
        int i = tabs.indexOf(t);
        tabs.remove(t);
        webHolder.removeView(t.web);
        t.web.destroy();
        if (tabs.isEmpty()) {
            current = null;
            switchTo(newTab(HOME));
            return;
        }
        if (t == current) {
            current = null;
            Tab next = t.parent != null && tabs.contains(t.parent) ? t.parent : tabs.get(Math.max(0, Math.min(i, tabs.size()) - 1));
            switchTo(next);
        }
        tabsCount.setText(String.valueOf(tabs.size()));
        tabsCount.setContentDescription("Panely: " + tabs.size());
    }

    private void load(Tab t, String url) {
        if (t.home() && !HOME.equals(url)) t.fromHome = true;
        t.url = url;
        t.pageUrl = url;
        if (t == current) {
            updateHome();
            showUrl();
        }
        t.web.loadUrl(url);
    }

    private void go(String text) {
        text = text.trim();
        if (text.isEmpty() || current == null) return;
        String url;
        if (text.matches("(?i)^(https?|about|file|data):.*")) url = text;
        else if (!text.contains(" ") && text.matches("^[^\\s/]+\\.[^\\s]{2,}.*")) url = "https://" + text;
        else url = Prefs.searchUrl(this, text);
        hideKeyboard();
        urlField.clearFocus();
        frame.requestFocus();
        load(current, url);
    }

    private void goHome(Tab t) {
        t.fromHome = false;
        t.url = HOME;
        t.title = "";
        t.web.loadUrl(HOME);
        if (t == current) {
            progress.setVisibility(View.GONE);
            updateHome();
            showUrl();
            updateNav();
        }
    }

    // ------------------------------------------------------------------ WebView

    /** WebView, které pozná přetažení nad horní okraj celé stránky (obnovení tažením dolů). */
    private static final class LiteWebView extends WebView {
        boolean atTop = true;

        LiteWebView(Context c) {
            super(c);
        }

        @Override
        protected void onOverScrolled(int x, int y, boolean clampedX, boolean clampedY) {
            super.onOverScrolled(x, y, clampedX, clampedY);
            atTop = y <= 0 && clampedY;
        }

        @Override
        protected void onScrollChanged(int l, int t, int ol, int ot) {
            super.onScrollChanged(l, t, ol, ot);
            if (t > 0) atTop = false;
        }
    }

    /** Most pro výběr prvku ke schování (picker.js); web smí jen schovat svoje vlastní prvky. */
    private final class Bridge {
        private final Tab tab;

        Bridge(Tab t) {
            tab = t;
        }

        /** Byla tahle adresa zablokovaná? (obrázek / rámec po reklamě se pak schová) */
        @android.webkit.JavascriptInterface
        public boolean wasBlocked(String url) {
            if (url == null) return false;
            synchronized (tab.blocked) {
                return tab.blocked.containsKey(url);
            }
        }

        /**
         * Styly webu na začátku stránky: schované prvky (Schovat prvek), pravidla seznamů pro web
         * a obecná pravidla bez klíče. on = blokování na webu běží, gen = vkládat obecná pravidla.
         */
        @android.webkit.JavascriptInterface
        public String cos(String host) {
            try {
                if (host == null || host.isEmpty()) return "{}";
                host = host.toLowerCase(java.util.Locale.ROOT);
                Filters.Engine fe = Filters.get(MainActivity.this).engine();
                boolean on = fe != null && Prefs.adblock(MainActivity.this) && !Sites.noBlock(MainActivity.this, host)
                        && !fe.pageAllowed(tab.pageUrl);
                // na X jen No ads X (reklamy pryč už v datech): žádná pravidla seznamů ani hlídání tříd na stránce –
                // X má tisíce atomických tříd a každé nové pravidlo by přepočítalo styly celé stránky (problikávání, trhání)
                boolean x = Prefs.xads(MainActivity.this) && isX("https://" + host + "/");
                boolean gen = on && !x && !fe.genericHidden(host);
                StringBuilder css = new StringBuilder(Sites.hiddenCss(MainActivity.this, host));
                java.util.Set<String> off = on ? Filters.genericOff(fe, host) : java.util.Collections.<String>emptySet();
                if (on) {
                    if (!x) for (String sel : fe.cosmetic(host)[0]) css.append(sel).append("{display:none!important}\n");
                    if (gen) for (String sel : fe.genComplex) if (!off.contains(sel)) css.append(sel).append("{display:none!important}\n");
                }
                tab.cosOff = off;
                tab.cosHost = host;
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("on", on);
                o.put("gen", gen);
                o.put("css", css.toString());
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        /** Obecná pravidla pro třídy a id, které se na stránce objevily (tokeny oddělené mezerou). */
        @android.webkit.JavascriptInterface
        public String cosGen(String host, String tokens) {
            Filters.Engine fe = Filters.get(MainActivity.this).engine();
            if (fe == null || tokens == null || host == null) return "";
            String h = host.toLowerCase(java.util.Locale.ROOT);
            java.util.Set<String> off = h.equals(tab.cosHost) && tab.cosOff != null ? tab.cosOff : Filters.genericOff(fe, h);
            return Filters.genFor(fe, tokens, off);
        }

        /** Správce hesel: jméno z kroku přihlášení, kde ještě není heslo. */
        @android.webkit.JavascriptInterface
        public void loginUser(String user) {
            if (user == null || user.isEmpty() || user.length() > 200) return;
            tab.lastUser = user;
            tab.lastUserAt = System.currentTimeMillis();
        }

        /** Správce hesel: stránka odeslala přihlášení – nabídnout uložení (web se bere z adresy panelu). */
        @android.webkit.JavascriptInterface
        public void loginSave(String user, String pass) {
            if (pass == null || pass.isEmpty() || pass.length() > 500 || user != null && user.length() > 300) return;
            main.post(() -> offerSave(tab, user, pass));
        }

        /** Správce hesel: klepnutí do pole jména / hesla – nabídnout vyplnění. */
        @android.webkit.JavascriptInterface
        public void loginFocus() {
            main.post(() -> offerFill(tab));
        }

        /** Diagnostika (No ads X, Prozkoumat místo) – jen do paměti aplikace. */
        @android.webkit.JavascriptInterface
        public void log(String text) {
            Diag.add(text);
        }

        @android.webkit.JavascriptInterface
        public void hide(String selector) {
            main.post(() -> {
                String host = Uri.parse(tab.url).getHost();
                if (host == null || selector == null || selector.isEmpty() || selector.length() > 500) return;
                Sites.addHidden(MainActivity.this, host, selector);
                toast("Prvek schován – pravidlo platí pro " + host);
            });
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private WebView makeWeb(Tab t) {
        LiteWebView w = new LiteWebView(this);
        w.addJavascriptInterface(new Bridge(t), "PNetLite");
        w.setBackgroundColor(0xFFFFFFFF);
        applySettings(t, w);
        // rolování celé stránky: návrat úplně nahoru lištu vrátí
        w.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            if (t == current && y <= 0) onPageScroll(0, 0);
        });
        // směr podle tahu prstem – funguje i na webech, které rolují vnitřní prvek (scrollY zůstává 0)
        float[] lastY = {0, 0};      // poslední Y, začátek tahu za horní okraj
        boolean[] pulling = {false};
        w.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    lastY[0] = ev.getY();
                    pulling[0] = false;
                    break;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dy = lastY[0] - ev.getY();
                    lastY[0] = ev.getY();
                    if (t == current && ev.getPointerCount() == 1) onPageScroll(1, Math.round(dy));
                    // obnovení tažením dolů: jen když je celá stránka nahoře a táhne se dál dolů
                    if (Prefs.pullRefresh(this) && w.atTop && w.getScrollY() == 0 && dy < 0 && !pulling[0]) {
                        pulling[0] = true;
                        lastY[1] = ev.getY();
                    }
                    if (pulling[0]) {
                        float d = ev.getY() - lastY[1];
                        if (d < 0 || w.getScrollY() > 0) {
                            pulling[0] = false;
                            pullIcon.animate().translationY(-dp(60)).alpha(0f).setDuration(120);
                        } else {
                            float shown = Math.min(d / 2, dp(110));
                            pullIcon.setTranslationY(shown - dp(48));
                            pullIcon.setAlpha(Math.min(1f, shown / dp(70)));
                            pullIcon.setRotation(shown * 3);
                        }
                    }
                    break;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (t == current) onPageTouchEnd();
                    if (pulling[0]) {
                        pulling[0] = false;
                        boolean go = ev.getActionMasked() == android.view.MotionEvent.ACTION_UP
                                && pullIcon.getTranslationY() + dp(48) >= dp(70);
                        if (go) {
                            pullIcon.animate().rotationBy(360).setDuration(400)
                                    .withEndAction(() -> pullIcon.animate().translationY(-dp(60)).alpha(0f).setDuration(150));
                            w.reload();
                        } else {
                            pullIcon.animate().translationY(-dp(60)).alpha(0f).setDuration(150);
                        }
                    }
                    break;
            }
            return false;
        });
        w.setOnLongClickListener(v -> onLongPress(t));
        w.setDownloadListener((url, ua, disposition, mime, length) -> download(url, ua, disposition, mime, t.url));
        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return external(req.getUrl());
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                if (HOME.equals(url) && !t.home()) return;
                t.url = url;
                t.pageUrl = url;
                t.progress = 0;
                if (t == current) hideFillChip();
                if (t.xads == null && Prefs.xads(MainActivity.this) && isX(url)) view.evaluateJavascript(xads(), null);
                applySite(t, url);
                if (t == current) {
                    progress.setVisibility(t.home() ? View.GONE : View.VISIBLE);
                    showUrl();
                    updateNav();
                    updateHome();
                    boolean media = isMediaUrl(url);
                    if (media != mediaView) {
                        mediaView = media;
                        applyBarVisibility();
                    }
                }
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                // starý WebView bez skriptů na začátku stránky – styly aspoň po prvním vykreslení
                if (t.filters == null) view.evaluateJavascript(Filters.START_SCRIPT, null);
                if (t.logins == null) view.evaluateJavascript(asset("logins.js"), null);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                t.progress = 100;
                if (t == current) {
                    progress.setVisibility(View.GONE);
                    updateNav();
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                if (url == null || HOME.equals(url)) return;
                t.url = url;
                t.pageUrl = url;
                if (Prefs.history(MainActivity.this) && !reload) Store.get(MainActivity.this).visit(view.getTitle(), url);
                if (t == current) {
                    showUrl();
                    updateNav();
                    boolean media = isMediaUrl(url);
                    if (media != mediaView) {
                        mediaView = media;
                        applyBarVisibility();
                    }
                }
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                if (req.isForMainFrame() || !Prefs.adblock(MainActivity.this)) return null;
                Uri page = null;
                try {
                    page = Uri.parse(t.pageUrl);
                } catch (Exception ignored) {
                }
                String ph = page == null ? null : page.getHost();
                if (ph != null && (Sites.noBlock(MainActivity.this, ph) || Sites.isAllowed(MainActivity.this, ph, req.getUrl().getHost()))) return null;
                String why = AdBlock.get(MainActivity.this).check(req.getUrl(), page, req.getRequestHeaders());
                if (why == null) return null;
                synchronized (t.blocked) {
                    t.blocked.put(req.getUrl().toString(), why);
                }
                if (page != null && isX(page.toString())) {
                    String path = req.getUrl().getPath();
                    Diag.add("BLOKOVÁNO " + req.getUrl().getHost() + (path == null ? "" : path.length() > 60 ? path.substring(0, 60) + "…" : path));
                }
                return AdBlock.empty();
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int p) {
                t.progress = p;
                if (t == current) {
                    progress.setProgress(p);
                    progress.setVisibility(p < 100 && !t.home() ? View.VISIBLE : View.GONE);
                    updateNav();
                }
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                t.title = title == null ? "" : title;
                if (Prefs.history(MainActivity.this)) Store.get(MainActivity.this).retitle(t.url, title);
            }

            @Override
            public void onReceivedIcon(WebView view, Bitmap icon) {
                Store.get(MainActivity.this).saveIcon(Uri.parse(t.url).getHost(), icon);
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                if (customView != null) {
                    cb.onCustomViewHidden();
                    return;
                }
                customView = view;
                customCallback = cb;
                fullHolder.addView(view, new FrameLayout.LayoutParams(-1, -1));
                fullHolder.setVisibility(View.VISIBLE);
                setFullScreen(true);
            }

            @Override
            public void onHideCustomView() {
                exitCustomView();
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    Intent i = params.createIntent();
                    if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(i, REQ_FILE);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }

            /** target=_blank / window.open – nový panel, Zpět ho zavře. */
            @Override
            public boolean onCreateWindow(WebView view, boolean dialog, boolean gesture, Message msg) {
                if (!gesture) return false;     // vyskakovací okna bez klepnutí ne
                Tab n = new Tab();
                n.url = "";
                n.parent = t;
                n.desktop = t.desktop;
                n.web = makeWeb(n);
                tabs.add(n);
                ((WebView.WebViewTransport) msg.obj).setWebView(n.web);
                msg.sendToTarget();
                switchTo(n);
                return true;
            }

            @Override
            public void onCloseWindow(WebView window) {
                closeTab(t);
            }

            @Override
            public void onPermissionRequest(PermissionRequest req) {
                main.post(() -> askWebPermission(req));
            }

            @Override
            public void onPermissionRequestCanceled(PermissionRequest req) {
                if (permDialog != null) permDialog.dismiss();
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                main.post(() -> askLocation(origin, cb));
            }
        });
        if (Prefs.xads(this) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                t.xads = WebViewCompat.addDocumentStartJavaScript(w, xads(), X_ORIGINS);
            } catch (Exception ignored) {
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                t.logins = WebViewCompat.addDocumentStartJavaScript(w, asset("logins.js"), ALL_ORIGINS);
            } catch (Exception ignored) {
            }
        }
        return w;
    }

    private void applySettings(Tab t) {
        if (t.web != null) applySettings(t, t.web);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void applySettings(Tab t, WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(Prefs.js(this));
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSafeBrowsingEnabled(false);
        s.setTextZoom(Sites.zoom(this, t.url == null ? null : Uri.parse(t.url).getHost()));
        // vynucené tmavé stránky (WebView je ztmaví samo, weby s vlastním tmavým režimem použijí ten)
        boolean dark = Prefs.dark(this);
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, dark);
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            androidx.webkit.WebSettingsCompat.setForceDark(s, dark ? androidx.webkit.WebSettingsCompat.FORCE_DARK_ON
                    : androidx.webkit.WebSettingsCompat.FORCE_DARK_OFF);
        }
        s.setUserAgentString(wantsDesktop(t, t.url) ? DESKTOP_UA : null);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, Prefs.thirdCookies(this));
        applyFilters(t, w);
        // No ads X zapnuto / vypnuto v nastavení
        if (t.xads != null && !Prefs.xads(this)) {
            t.xads.remove();
            t.xads = null;
        } else if (t.xads == null && Prefs.xads(this) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                t.xads = WebViewCompat.addDocumentStartJavaScript(w, xads(), X_ORIGINS);
            } catch (Exception ignored) {
            }
        }
    }

    private static final Set<String> ALL_ORIGINS = java.util.Collections.singleton("*");

    /**
     * Skript na začátek každé stránky (všechny weby i rámce): styly webu a obecná pravidla podle toho,
     * co na stránce je. Pravidla si bere ze seznamů přes PNetLite, takže se po aktualizaci nemusí měnit.
     */
    private void applyFilters(Tab t, WebView w) {
        if (t.filters != null || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return;
        try {
            t.filters = WebViewCompat.addDocumentStartJavaScript(w, Filters.START_SCRIPT, ALL_ORIGINS);
        } catch (Exception ignored) {
        }
    }

    private boolean wantsDesktop(Tab t, String url) {
        String host = url == null ? null : Uri.parse(url).getHost();
        return t.desktop || (host != null && Sites.desktop(this, host));
    }

    /** Nastavení webu při začátku načítání: písmo; verze pro počítač (při změně stránku načte znovu). */
    private void applySite(Tab t, String url) {
        String host = Uri.parse(url).getHost();
        WebSettings s = t.web.getSettings();
        s.setTextZoom(Sites.zoom(this, host));
        boolean desk = wantsDesktop(t, url);
        boolean isDesk = DESKTOP_UA.equals(s.getUserAgentString());
        if (desk != isDesk) {
            s.setUserAgentString(desk ? DESKTOP_UA : null);
            t.web.stopLoading();
            t.web.loadUrl(url);
        }
    }

    private String asset(String name) {
        try (InputStream in = getAssets().open(name)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return "";
        }
    }

    private String picker() {
        if (pickerScript == null) {
            try (InputStream in = getAssets().open("picker.js")) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                pickerScript = out.toString(StandardCharsets.UTF_8.name());
            } catch (Exception e) {
                pickerScript = "";
            }
        }
        return pickerScript;
    }

    private String xads() {
        if (xadsScript == null) {
            try (InputStream in = getAssets().open("xads.js")) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                xadsScript = out.toString(StandardCharsets.UTF_8.name());
            } catch (Exception e) {
                xadsScript = "";
            }
        }
        return xadsScript;
    }

    private static boolean isX(String url) {
        try {
            String h = Uri.parse(url).getHost();
            return h != null && (h.equals("x.com") || h.endsWith(".x.com") || h.equals("twitter.com") || h.endsWith(".twitter.com"));
        } catch (Exception e) {
            return false;
        }
    }

    /** Fotka nebo video přes celou stránku (prohlížeč médií na X). */
    private static boolean isMediaUrl(String url) {
        if (url == null || !isX(url)) return false;
        String p = Uri.parse(url).getPath();
        return p != null && p.matches(".*/(photo|video)/\\d+/?");
    }

    /** Odkazy mimo web (mailto:, tel:, intent://, obchod …) otevře jiná aplikace. */
    private boolean external(Uri uri) {
        String s = uri.getScheme();
        if (s == null) return false;
        s = s.toLowerCase();
        if (s.equals("http") || s.equals("https") || s.equals("about") || s.equals("data") || s.equals("blob")
                || s.equals("javascript")) return false;
        try {
            if (s.equals("intent")) {
                Intent i = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                i.addCategory(Intent.CATEGORY_BROWSABLE);
                i.setComponent(null);
                i.setSelector(null);
                try {
                    startActivity(i);
                } catch (Exception e) {
                    String fb = i.getStringExtra("browser_fallback_url");
                    if (fb != null && current != null) current.web.loadUrl(fb);
                }
            } else {
                startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
            }
        } catch (Exception e) {
            toast("Žádná aplikace to neotevře");
        }
        return true;
    }

    // ------------------------------------------------------------------ kamera, mikrofon, poloha pro weby

    /** Kamera / mikrofon na žádost webu: zeptá se, rozhodnutí si pamatuje pro web (smazat jde v Nastavení). */
    private void askWebPermission(PermissionRequest req) {
        String origin = req.getOrigin() == null ? "" : req.getOrigin().toString();
        List<String> res = new ArrayList<>();
        List<String> sys = new ArrayList<>();
        StringBuilder what = new StringBuilder();
        for (String r : req.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) {
                res.add(r);
                sys.add(android.Manifest.permission.CAMERA);
                what.append(what.length() > 0 ? " a " : "").append("kameru");
            } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) {
                res.add(r);
                sys.add(android.Manifest.permission.RECORD_AUDIO);
                what.append(what.length() > 0 ? " a " : "").append("mikrofon");
            }
        }
        if (res.isEmpty()) {
            req.deny();
            return;
        }
        String key = "perm:" + origin + ":" + String.join(",", res);
        String saved = Prefs.of(this).getString(key, null);
        Runnable grant = () -> withAndroidPermissions(sys, ok -> {
            if (ok) req.grant(res.toArray(new String[0]));
            else req.deny();
        });
        if ("allow".equals(saved)) {
            grant.run();
            return;
        }
        if ("deny".equals(saved)) {
            req.deny();
            return;
        }
        permPrompt(displayUrl(origin) + " chce použít " + what + ".", allow -> {
            Prefs.of(this).edit().putString(key, allow ? "allow" : "deny").apply();
            if (allow) grant.run();
            else req.deny();
        });
    }

    private void askLocation(String origin, GeolocationPermissions.Callback cb) {
        String key = "perm:" + origin + ":geo";
        String saved = Prefs.of(this).getString(key, null);
        List<String> sys = new ArrayList<>();
        sys.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
        sys.add(android.Manifest.permission.ACCESS_COARSE_LOCATION);
        Runnable grant = () -> withAndroidPermissions(sys, ok -> cb.invoke(origin, ok, false));
        if ("allow".equals(saved)) {
            grant.run();
            return;
        }
        if ("deny".equals(saved)) {
            cb.invoke(origin, false, false);
            return;
        }
        permPrompt(displayUrl(origin) + " chce znát tvoji polohu.", allow -> {
            Prefs.of(this).edit().putString(key, allow ? "allow" : "deny").apply();
            if (allow) grant.run();
            else cb.invoke(origin, false, false);
        });
    }

    interface OnBool {
        void set(boolean v);
    }

    private void permPrompt(String text, OnBool done) {
        if (permDialog != null) permDialog.dismiss();
        boolean[] answered = {false};
        permDialog = new AlertDialog.Builder(this)
                .setTitle("Oprávnění webu")
                .setMessage(text + "\n\nVolba se pro tenhle web zapamatuje (smazat jde v Nastavení).")
                .setPositiveButton("Povolit", (d, w) -> {
                    answered[0] = true;
                    done.set(true);
                })
                .setNegativeButton("Zakázat", (d, w) -> {
                    answered[0] = true;
                    done.set(false);
                })
                .setOnDismissListener(d -> {
                    permDialog = null;
                    if (!answered[0]) done.set(false);
                })
                .show();
    }

    /** Systémová oprávnění aplikace (kamera, mikrofon, poloha) – zeptá se Android, pokud ještě nejsou. */
    private void withAndroidPermissions(List<String> perms, OnBool done) {
        List<String> missing = new ArrayList<>();
        for (String p : perms) if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (missing.isEmpty()) {
            done.set(true);
            return;
        }
        afterPerm = () -> {
            boolean any = false;
            for (String p : perms) if (checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED) any = true;
            done.set(any);
        };
        requestPermissions(missing.toArray(new String[0]), REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == REQ_PERM && afterPerm != null) {
            Runnable r = afterPerm;
            afterPerm = null;
            r.run();
        }
    }

    // ------------------------------------------------------------------ podržení na odkazu / obrázku

    private boolean onLongPress(Tab t) {
        WebView.HitTestResult h = t.web.getHitTestResult();
        int type = h.getType();
        String extra = h.getExtra();
        if (extra == null) return false;
        if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
            linkMenu(extra, null);
            return true;
        }
        if (type == WebView.HitTestResult.IMAGE_TYPE) {
            linkMenu(null, extra);
            return true;
        }
        if (type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            Message msg = main.obtainMessage();
            t.web.requestFocusNodeHref(msg);
            String href = msg.getData().getString("url");
            linkMenu(href != null && !href.isEmpty() ? href : null, extra);
            return true;
        }
        return false;
    }

    private void linkMenu(String link, String image) {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (link != null) {
            items.add("Otevřít v novém panelu");
            acts.add(() -> {
                Tab n = newTab(link);
                n.parent = current;
                switchTo(n);
            });
            items.add("Otevřít na pozadí");
            acts.add(() -> {
                newTab(link);
                tabsCount.setText(String.valueOf(tabs.size()));
                tabsCount.setContentDescription("Panely: " + tabs.size());
                toast("Otevřeno na pozadí");
            });
            items.add("Kopírovat odkaz");
            acts.add(() -> copy(link));
            items.add("Sdílet odkaz");
            acts.add(() -> share(link));
        }
        if (image != null && (image.startsWith("http://") || image.startsWith("https://"))) {
            items.add("Otevřít obrázek");
            acts.add(() -> switchTo(newTab(image)));
            items.add("Stáhnout obrázek");
            acts.add(() -> download(image, null, null, null, current == null ? null : current.url));
        }
        if (items.isEmpty()) return;
        new AlertDialog.Builder(this)
                .setTitle(link != null ? link : image)
                .setItems(items.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .show();
    }

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("odkaz", s));
        if (Build.VERSION.SDK_INT < 33) toast("Zkopírováno");
    }

    private void share(String s) {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, s), null));
    }

    // ------------------------------------------------------------------ stahování

    private void download(String url, String ua, String disposition, String mime, String referer) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            toast("Tenhle typ stahování PNet Lite neumí");
            return;
        }
        try {
            String name = fileName(url, disposition, mime);
            if ((mime == null || mime.isEmpty() || mime.equals("application/octet-stream"))) {
                String ext = extension(name);
                String m = ext == null ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                if (m != null) mime = m;
            }
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            if (mime != null && !mime.isEmpty()) r.setMimeType(mime);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) r.addRequestHeader("Cookie", cookies);
            r.addRequestHeader("User-Agent", ua != null ? ua : current.web.getSettings().getUserAgentString());
            if (referer != null && referer.startsWith("http")) r.addRequestHeader("Referer", referer);
            r.setTitle(name);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
            toast("Stahuje se: " + name);
        } catch (Exception e) {
            toast("Stažení se nepovedlo");
        }
    }

    /** Název z Content-Disposition, jinak z adresy; přípona se doplní jen podle známého typu (nikdy .bin). */
    static String fileName(String url, String disposition, String mime) {
        String name = null;
        if (disposition != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(disposition);
            if (m.find()) {
                try {
                    String cs = m.group(1).trim();
                    name = java.net.URLDecoder.decode(m.group(2).trim().replace("+", "%2B"), cs.isEmpty() ? "UTF-8" : cs);
                } catch (Exception ignored) {
                }
            }
            if (name == null) {
                m = java.util.regex.Pattern.compile("filename\\s*=\\s*(\"([^\"]*)\"|[^;]+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                        .matcher(disposition);
                if (m.find()) name = m.group(2) != null ? m.group(2) : m.group(1).trim();
            }
        }
        if (name == null || name.trim().isEmpty()) {
            try {
                name = Uri.parse(url).getLastPathSegment();
            } catch (Exception ignored) {
            }
        }
        if (name != null) {
            int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
            if (slash >= 0) name = name.substring(slash + 1);
            name = name.replaceAll("[\\x00-\\x1f:*?\"<>|]", "_").trim();
            while (name.startsWith(".")) name = name.substring(1);
        }
        if (name == null || name.isEmpty()) name = "stazeny-soubor";
        if (name.length() > 120) {
            String ext = extension(name);
            name = name.substring(0, 110) + (ext != null ? "." + ext : "");
        }
        if (extension(name) == null) {
            String ext = mime == null ? null : MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            if (ext == null) {
                try {
                    String f = Uri.parse(url).getQueryParameter("format");
                    if (f != null && f.matches("[A-Za-z0-9]{2,5}")) ext = f.toLowerCase();
                } catch (Exception ignored) {
                }
            }
            if (ext != null && !ext.equals("bin")) name = name + "." + ext;
        }
        return name;
    }

    static String extension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) return null;
        String ext = name.substring(dot + 1).toLowerCase();
        if (ext.length() > 8 || !ext.matches("[a-z0-9]*[a-z][a-z0-9]*")) return null;
        return ext;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_QR) {
            String text = res == RESULT_OK && data != null ? data.getStringExtra("text") : null;
            if (text != null && !text.trim().isEmpty()) go(text.trim());
            return;
        }
        if (req == REQ_FILE && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCallback = null;
        }
    }

    // ------------------------------------------------------------------ lišta

    private void onPageScroll(int y, int dy) {
        if ("fixed".equals(barMode)) return;
        if ((urlField.hasFocus() && imeUp) || findBar.getVisibility() == View.VISIBLE || fullScreen) return;
        if (y <= 0) {
            scrollAcc = 0;
            showBar();
            return;
        }
        if (dy == 0) return;
        // jako Quetta / Chromium: lišta jede plynule s prstem, po puštění docvakne
        float h = bottomBar.getHeight();
        if (h <= 0) return;
        bottomBar.animate().cancel();
        float off = Math.max(0, Math.min(h, bottomBar.getTranslationY() + dy));
        // stránka se během tahu nezmenšuje/nezvětšuje (lišta jede přes ni) – velikost se upraví až po dojetí lišty;
        // změna velikosti při každém pohybu prstu nutila weby (X) přepočítávat celou stránku = problikávání a trhání
        bottomBar.setTranslationY(off);
        barDragged = true;
        barHidden = off >= h;
    }

    /** Prst pustil stránku: napůl vysunutá lišta dojede tam, kam má blíž. */
    private void onPageTouchEnd() {
        if (!barDragged) return;
        barDragged = false;
        if (!"auto".equals(barMode)) return;
        float h = bottomBar.getHeight();
        float off = bottomBar.getTranslationY();
        if (h <= 0 || off <= 0 || off >= h) {
            layoutWeb();
            return;
        }
        if (off > h / 2) hideBar();
        else showBar();
    }

    private void hideBar() {
        float h = bottomBar.getHeight();
        if (barHidden && bottomBar.getTranslationY() >= h) return;
        barHidden = true;
        bottomBar.animate().cancel();
        bottomBar.animate().translationY(h).setDuration(160).withEndAction(this::layoutWeb);
    }

    private void showBar() {
        if (!barHidden && bottomBar.getTranslationY() <= 0) return;
        barHidden = false;
        bottomBar.animate().cancel();
        bottomBar.animate().translationY(0).setDuration(160).withEndAction(this::layoutWeb);
    }

    /** Lišta úplně pryč: video přes celou obrazovku, fotka/video na X, psaní do stránky. */
    private void applyBarVisibility() {
        boolean typing = imeUp && !urlField.hasFocus() && findBar.getVisibility() != View.VISIBLE;
        boolean gone = fullScreen || typing || (mediaView && !urlField.hasFocus() && findBar.getVisibility() != View.VISIBLE);
        bottomBar.setVisibility(gone ? View.GONE : View.VISIBLE);
        layoutWeb();
    }

    /** Stránka končí nad viditelnou částí lišty (a nad klávesnicí). */
    private void layoutWeb() {
        if (webHolder == null || bottomBar == null) return;
        int bar = bottomBar.getVisibility() == View.VISIBLE
                ? Math.max(0, Math.round(bottomBar.getHeight() - bottomBar.getTranslationY())) : 0;
        int m = Math.max(imeHeight, bar);
        FrameLayout.LayoutParams wl = (FrameLayout.LayoutParams) webHolder.getLayoutParams();
        if (wl.bottomMargin != m) {
            wl.bottomMargin = m;
            webHolder.setLayoutParams(wl);
        }
    }

    private void setFullScreen(boolean full) {
        fullScreen = full;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                if (full) {
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    c.hide(WindowInsets.Type.systemBars());
                } else {
                    c.show(WindowInsets.Type.systemBars());
                }
            }
            frame.requestApplyInsets();
        }
        applyBarVisibility();
    }

    private void exitCustomView() {
        if (customView == null) return;
        fullHolder.removeView(customView);
        fullHolder.setVisibility(View.GONE);
        customView = null;
        if (customCallback != null) customCallback.onCustomViewHidden();
        customCallback = null;
        setFullScreen(false);
    }

    private void showUrl() {
        if (urlField.hasFocus() || current == null) return;
        String host = current.home() ? null : Uri.parse(current.url).getHost();
        urlField.setText(current.home() ? "" : host != null ? displayUrl(host) : displayUrl(current.url));
    }

    static String displayUrl(String url) {
        if (url == null) return "";
        String s = url.replaceFirst("^https?://", "").replaceFirst("^www\\.", "");
        if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private void updateNav() {
        if (current == null) return;
        boolean back = !current.home() && (current.web.canGoBack() || current.fromHome || current.parent != null);
        navBack.setAlpha(back ? 1f : 0.35f);
        navShield.setAlpha(current.home() ? 0.35f : 1f);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(frame.getWindowToken(), 0);
    }

    // ------------------------------------------------------------------ našeptávač

    private void suggest(String q) {
        suggestBox.removeAllViews();
        if (q.trim().isEmpty()) {
            hideSuggestions();
            return;
        }
        for (Store.Item it : Store.get(this).suggest(q.trim(), 6)) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(16), dp(8), dp(16), dp(8));
            row.addView(Ui.line(this, it.title, 14, Ui.TEXT));
            row.addView(Ui.line(this, displayUrl(it.url), 12, Ui.TEXT_DIM));
            row.setOnClickListener(v -> {
                hideKeyboard();
                urlField.clearFocus();
                load(current, it.url);
            });
            suggestBox.addView(row);
        }
        suggestBox.setVisibility(suggestBox.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    private void hideSuggestions() {
        suggestBox.removeAllViews();
        suggestBox.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------------ úvodní stránka

    private void updateHome() {
        if (current == null) return;
        if (!current.home()) {
            homeView.setVisibility(View.GONE);
            return;
        }
        homeView.removeAllViews();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(40), dp(16), dp(16));
        homeView.addView(col);

        LinearLayout logo = new LinearLayout(this);
        logo.setGravity(Gravity.CENTER);
        ImageView li = new ImageView(this);
        li.setImageResource(R.mipmap.ic_launcher);
        logo.addView(li, new LinearLayout.LayoutParams(dp(56), dp(56)));
        TextView lt = Ui.text(this, "PNet Lite", 28, Ui.TEXT);
        lt.setPadding(dp(12), 0, 0, 0);
        logo.addView(lt);
        col.addView(logo);

        TextView head = Ui.text(this, "Rychlý přístup", 15, Ui.TEXT);
        head.setPadding(dp(4), dp(28), dp(4), dp(8));
        col.addView(head);

        List<Store.Item> favs = Store.get(this).favs;
        if (favs.isEmpty()) {
            TextView hint = Ui.text(this, "Stránku sem přidáš hvězdičkou v liště.", 13, Ui.TEXT_DIM);
            hint.setPadding(dp(4), dp(4), dp(4), dp(8));
            col.addView(hint);
        }
        LinearLayout row = null;
        for (int i = 0; i < favs.size(); i++) {
            if (i % 4 == 0) {
                row = new LinearLayout(this);
                col.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            row.addView(tile(favs.get(i), i), new LinearLayout.LayoutParams(0, -2, 1f));
        }
        if (row != null) for (int k = row.getChildCount(); k < 4; k++) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        homeView.setVisibility(View.VISIBLE);
    }

    private View tile(Store.Item it, int index) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(dp(4), dp(8), dp(4), dp(8));
        FrameLayout circle = new FrameLayout(this);
        circle.setBackground(Ui.edged(this, Ui.RAL7021, dp(14)));
        String host = Uri.parse(it.url).getHost();
        Bitmap ic = Store.get(this).icon(host);
        if (ic != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(ic);
            circle.addView(iv, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        } else {
            String base = host == null ? "?" : (host.startsWith("www.") ? host.substring(4) : host);
            TextView letter = Ui.text(this, base.isEmpty() ? "?" : base.substring(0, 1).toUpperCase(), 17, Ui.TEXT);
            letter.setGravity(Gravity.CENTER);
            circle.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        }
        t.addView(circle, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView tv = Ui.line(this, it.title, 11, Ui.TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(6), 0, 0);
        t.addView(tv, new LinearLayout.LayoutParams(-1, -2));
        t.setOnClickListener(v -> {
            hideKeyboard();
            urlField.clearFocus();
            load(current, it.url);
        });
        t.setOnLongClickListener(v -> {
            Store st = Store.get(this);
            new AlertDialog.Builder(this)
                    .setTitle(it.title)
                    .setItems(new String[]{"Otevřít v novém panelu", "Přejmenovat", "Posunout doleva", "Posunout doprava",
                            "Odebrat z Rychlého přístupu"}, (d, w) -> {
                        if (w == 0) switchTo(newTab(it.url));
                        else if (w == 1) rename(it);
                        else if (w == 2) {
                            st.moveFav(index, index - 1);
                            updateHome();
                        } else if (w == 3) {
                            st.moveFav(index, index + 1);
                            updateHome();
                        } else {
                            st.removeFav(it);
                            updateHome();
                        }
                    }).show();
            return true;
        });
        return t;
    }

    private void rename(Store.Item it) {
        EditText e = new EditText(this);
        e.setText(it.title);
        e.setSingleLine(true);
        e.setTextColor(Ui.TEXT);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(e);
        new AlertDialog.Builder(this)
                .setTitle("Přejmenovat")
                .setView(box)
                .setPositiveButton("Uložit", (d, w) -> {
                    Store.get(this).renameFav(it, e.getText().toString().trim());
                    updateHome();
                })
                .setNegativeButton("Zrušit", null)
                .show();
    }

    // ------------------------------------------------------------------ menu, panely, historie

    private Dialog sheet(View content) {
        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(8), dp(14), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.RAL7015);
        bg.setStroke(Math.max(1, dp(1)), Ui.EDGE);
        bg.setCornerRadii(new float[]{dp(28), dp(28), dp(28), dp(28), 0, 0, 0, 0});
        root.setBackground(bg);
        View handle = new View(this);
        handle.setBackground(Ui.round(0x80FFFFFF, dp(3)));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(36), dp(5));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(10);
        root.addView(handle, hlp);
        root.addView(content);
        d.setContentView(root);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.setLayout(-1, -2);
            w.setGravity(Gravity.BOTTOM);
        }
        popup = d;
        // zavírání předchozího panelu (menu) doběhne až po otevření nového – nesmí ho „odpojit“
        d.setOnDismissListener(x -> {
            if (popup == d) popup = null;
        });
        d.show();
        return d;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.edged(this, Ui.RAL7021, dp(24)));
        c.setPadding(dp(6), dp(6), dp(6), dp(6));
        return c;
    }

    /** Řádek menu jako v PNetu: název zarovnaný doprava k ikoně, ikony v jednom sloupci. */
    private void row(LinearLayout parent, int icon, String label, Runnable r) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        row.setPadding(dp(20), 0, dp(22), 0);
        row.setClickable(true);
        TextView tv = Ui.line(this, label, 15, Ui.TEXT);
        tv.setGravity(Gravity.END);
        tv.setPadding(0, 0, dp(16), 0);
        row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.TEXT);
        row.addView(iv, new LinearLayout.LayoutParams(dp(26), dp(26)));
        row.setOnClickListener(v -> {
            if (popup != null) popup.dismiss();
            r.run();
        });
        parent.addView(row, new LinearLayout.LayoutParams(-1, dp(46)));
    }

    private void tile(LinearLayout row, int icon, String label, Runnable r) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(14), 0, dp(12));
        t.setBackground(Ui.edged(this, Ui.TILE, dp(20)));
        t.setClickable(true);
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.TEXT);
        t.addView(iv, new LinearLayout.LayoutParams(dp(28), dp(28)));
        TextView tv = Ui.line(this, label, 13, Ui.TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(4), dp(8), dp(4), 0);
        t.addView(tv);
        t.setOnClickListener(v -> {
            if (popup != null) popup.dismiss();
            r.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.leftMargin = dp(4);
        lp.rightMargin = dp(4);
        row.addView(t, lp);
    }

    private ImageView icon(int res, Runnable r) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(Ui.TEXT);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setOnClickListener(v -> {
            if (popup != null) popup.dismiss();
            r.run();
        });
        return iv;
    }

    /** Menu jako v PNetu: seznam funkcí, řádek webu (hvězdička, sdílení) a dlaždice dole u palce. */
    private void showMenu() {
        hideKeyboard();
        boolean page = current != null && !current.home();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        LinearLayout card = card();
        card.setPadding(0, dp(6), 0, dp(6));
        if (page) row(card, R.drawable.ic_print, "Uložit jako PDF", this::printPdf);
        if (page) row(card, R.drawable.ic_search, "Najít na stránce", this::openFind);
        if (page) row(card, R.drawable.ic_public, current.desktop ? "Verze pro mobil" : "Verze pro počítač", () -> {
            current.desktop = !current.desktop;
            applySettings(current);
            current.web.reload();
        });
        if (page) row(card, R.drawable.ic_add_to_home_screen, "Přidat na plochu", () -> addToHome(current));
        if (page) row(card, R.drawable.ic_block, "Schovat prvek", () -> current.web.evaluateJavascript(picker(), null));
        if (page) row(card, R.drawable.ic_format_size, "Velikost písma", this::textSizeDialog);
        if (page) row(card, R.drawable.ic_translate, isTranslated(current.url) ? "Původní stránka" : "Přeložit stránku",
                () -> translate(current));
        if (!page) row(card, R.drawable.ic_history, "Historie", this::showHistory);
        row(card, R.drawable.ic_key, "Hesla", () -> startActivity(new Intent(this, PasswordsActivity.class)));
        if (page) row(card, R.drawable.ic_list_alt, "Diagnostika blokování", this::showDiag);
        if (page) {
            View d = new View(this);
            d.setBackgroundColor(Ui.EDGE);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, dp(1));
            dl.setMargins(dp(16), dp(4), dp(16), dp(4));
            card.addView(d, dl);
            LinearLayout head = new LinearLayout(this);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(dp(20), dp(2), dp(8), dp(2));
            String host = Uri.parse(current.url).getHost();
            TextView name = Ui.line(this, (host != null ? displayUrl(host) : current.title) + "  ›", 17, Ui.TEXT_DIM);
            name.setPadding(0, dp(10), 0, dp(10));
            if (host != null) name.setOnClickListener(v -> {
                if (popup != null) popup.dismiss();
                siteSettings(current, host);
            });
            head.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            boolean fav = Store.get(this).isBookmark(current.url);
            head.addView(icon(fav ? R.drawable.ic_star_fill : R.drawable.ic_star, () -> {
                Store st = Store.get(this);
                boolean now = st.toggleBookmark(current.title, current.url);
                toast(now ? "Přidáno do záložek" : "Odebráno ze záložek");
            }), new LinearLayout.LayoutParams(dp(48), dp(44)));
            head.addView(icon(R.drawable.ic_share, () -> share(current.url)), new LinearLayout.LayoutParams(dp(48), dp(44)));
            card.addView(head);
        }
        box.addView(card);

        // navigace, která se do lišty nevešla
        LinearLayout nav = card();
        LinearLayout navRow = new LinearLayout(this);
        navRow.setPadding(dp(4), dp(2), dp(4), dp(2));
        ImageView fwd = icon(R.drawable.ic_arrow_forward, () -> {
            if (current != null && current.web.canGoForward()) current.web.goForward();
        });
        fwd.setAlpha(current != null && current.web.canGoForward() ? 1f : 0.35f);
        navRow.addView(fwd, new LinearLayout.LayoutParams(0, dp(52), 1f));
        boolean loading = page && current.progress < 100;
        ImageView rl = icon(loading ? R.drawable.ic_close : R.drawable.ic_refresh, () -> {
            if (current == null || current.home()) return;
            if (current.progress < 100) current.web.stopLoading();
            else current.web.reload();
        });
        rl.setAlpha(page ? 1f : 0.35f);
        navRow.addView(rl, new LinearLayout.LayoutParams(0, dp(52), 1f));
        boolean quick = page && Store.get(this).isFav(current.url);
        ImageView qa = icon(quick ? R.drawable.ic_star_fill : R.drawable.ic_star, () -> {
            if (current == null || current.home()) return;
            Store.get(this).toggleFav(current.title, current.url);
            toast(Store.get(this).isFav(current.url) ? "Přidáno do Rychlého přístupu" : "Odebráno z Rychlého přístupu");
        });
        qa.setAlpha(page ? 1f : 0.35f);
        navRow.addView(qa, new LinearLayout.LayoutParams(0, dp(52), 1f));
        navRow.addView(icon(R.drawable.ic_note_add, () -> switchTo(newTab(HOME))), new LinearLayout.LayoutParams(0, dp(52), 1f));
        navRow.addView(icon(R.drawable.ic_close, () -> closeTab(current)), new LinearLayout.LayoutParams(0, dp(52), 1f));
        nav.addView(navRow);
        LinearLayout.LayoutParams navp = new LinearLayout.LayoutParams(-1, -2);
        navp.topMargin = dp(12);
        box.addView(nav, navp);

        LinearLayout c1 = card();
        LinearLayout.LayoutParams c1p = new LinearLayout.LayoutParams(-1, -2);
        c1p.topMargin = dp(12);
        LinearLayout tiles = new LinearLayout(this);
        tiles.setPadding(dp(4), dp(4), dp(4), dp(4));
        tile(tiles, R.drawable.ic_star, "Záložky", this::showBookmarks);
        tile(tiles, R.drawable.ic_history, "Historie", this::showHistory);
        tile(tiles, R.drawable.ic_download, "Stahování", () -> {
            try {
                startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
            } catch (Exception e) {
                toast("Správce stahování není k dispozici");
            }
        });
        tile(tiles, R.drawable.ic_settings, "Nastavení", () -> startActivity(new Intent(this, SettingsActivity.class)));
        c1.addView(tiles);
        box.addView(c1, c1p);
        sheet(box);
    }

    /** Nastavení jednoho webu: písmo, verze pro počítač, blokování, schované prvky, cookies. */
    private void siteSettings(Tab t, String host) {
        LinearLayout c = card();
        c.setPadding(dp(16), dp(12), dp(16), dp(14));
        c.addView(Ui.text(this, displayUrl(host), 17, Ui.TEXT));

        int global = Prefs.textZoom(this);
        int site = Prefs.of(this).getInt("site:" + host + ":zoom", 0);
        TextView zv = Ui.text(this, "", 14, Ui.TEXT_DIM);
        zv.setPadding(0, dp(12), 0, 0);
        c.addView(zv);
        android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(11);     // 0 = podle nastavení, 1..11 = 80..130 %
        bar.setProgress(site == 0 ? 0 : (site - 80) / 5 + 1);
        bar.setProgressTintList(ColorStateList.valueOf(Ui.TEXT));
        bar.setThumbTintList(ColorStateList.valueOf(Ui.TEXT));
        Runnable label = () -> zv.setText(bar.getProgress() == 0 ? "Velikost písma: podle nastavení (" + global + " %)"
                : "Velikost písma: " + (80 + (bar.getProgress() - 1) * 5) + " %");
        label.run();
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar b, int p, boolean user) {
                label.run();
                Sites.setZoom(MainActivity.this, host, p == 0 ? 0 : 80 + (p - 1) * 5);
                t.web.getSettings().setTextZoom(Sites.zoom(MainActivity.this, host));
            }

            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        c.addView(bar, new LinearLayout.LayoutParams(-1, dp(44)));

        c.addView(siteSwitch("Verze pro počítač", Sites.desktop(this, host), v -> {
            Sites.setDesktop(this, host, v);
            applySite(t, t.url);
        }));
        c.addView(siteSwitch("Blokovat reklamy", !Sites.noBlock(this, host), v -> {
            Sites.setNoBlock(this, host, !v);
            t.web.reload();
        }));
        List<String> rules = Sites.hidden(this, host);
        if (!rules.isEmpty()) {
            TextView rh = Ui.text(this, "Schované prvky – klepnutím pravidlo zrušíš:", 13, Ui.TEXT_DIM);
            rh.setPadding(0, dp(12), 0, dp(4));
            c.addView(rh);
            for (String sel : rules) {
                String last = sel.contains(">") ? sel.substring(sel.lastIndexOf('>') + 1).trim() : sel;
                TextView r = Ui.text(this, "✕  " + last.replace("\\", "") + (sel.contains(">") ? "  (" + (sel.split(">").length) + " úrovní)" : ""), 13, Ui.TEXT);
                r.setPadding(dp(4), dp(8), dp(4), dp(8));
                r.setOnClickListener(v -> {
                    Sites.removeHidden(this, host, sel);
                    c.removeView(r);
                    t.web.reload();
                    toast("Pravidlo zrušeno");
                });
                c.addView(r);
            }
            if (rules.size() > 1) c.addView(siteButton("Zobrazit všechny schované prvky (" + rules.size() + ")", () -> {
                Sites.clearHidden(this, host);
                t.web.reload();
                toast("Schované prvky jsou zpět");
            }));
        }
        c.addView(siteButton("Smazat cookies webu", () -> {
            Sites.clearCookies(t.url);
            toast("Cookies webu smazány");
        }));
        sheet(c);
    }

    private android.widget.Switch siteSwitch(String text, boolean on, OnBool cb) {
        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setText(text);
        sw.setTextSize(15);
        sw.setTextColor(Ui.TEXT);
        sw.setChecked(on);
        sw.setPadding(0, dp(8), 0, dp(8));
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(st, new int[]{Ui.TEXT, Ui.SWITCH_OFF_THUMB}));
        sw.setTrackTintList(new ColorStateList(st, new int[]{0xFF9EA3A8, Ui.SWITCH_OFF_TRACK}));
        sw.setOnCheckedChangeListener((b, v) -> cb.set(v));
        return sw;
    }

    private TextView siteButton(String text, Runnable r) {
        TextView b = Ui.text(this, text, 15, Ui.TEXT);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.edged(this, Ui.RAL7015, dp(14)));
        b.setOnClickListener(v -> {
            if (popup != null) popup.dismiss();
            r.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(46));
        lp.topMargin = dp(8);
        b.setLayoutParams(lp);
        return b;
    }

    /** Velikost písma pro všechny weby: 80–130 %, po 5 %. */
    private void textSizeDialog() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(20), dp(8), dp(20), 0);
        TextView val = Ui.text(this, Prefs.textZoom(this) + " %", 16, Ui.TEXT);
        val.setGravity(Gravity.CENTER);
        c.addView(val);
        android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(10);
        bar.setProgress((Math.max(80, Math.min(130, Prefs.textZoom(this))) - 80) / 5);
        bar.setProgressTintList(ColorStateList.valueOf(Ui.TEXT));
        bar.setThumbTintList(ColorStateList.valueOf(Ui.TEXT));
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar b, int p, boolean user) {
                int z = 80 + p * 5;
                val.setText(z + " %");
                Prefs.of(MainActivity.this).edit().putInt(Prefs.TEXT_ZOOM, z).apply();
                for (Tab t : tabs) t.web.getSettings().setTextZoom(Sites.zoom(MainActivity.this, Uri.parse(t.url).getHost()));
            }

            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        c.addView(bar, new LinearLayout.LayoutParams(-1, dp(48)));
        new AlertDialog.Builder(this).setTitle("Velikost písma").setView(c).setPositiveButton("Hotovo", null).show();
    }

    // ------------------------------------------------------------------ přehled panelů (jako v PNetu)

    private void captureThumb(Tab t) {
        if (t == null || t.home() || t.web.getWidth() == 0 || t.web.getHeight() == 0) return;
        try {
            int w = t.web.getWidth(), h = Math.min(t.web.getHeight(), w * 4 / 3);
            Bitmap b = Bitmap.createBitmap(w / 3, h / 3, Bitmap.Config.RGB_565);
            android.graphics.Canvas c = new android.graphics.Canvas(b);
            c.scale(1 / 3f, 1 / 3f);
            c.translate(-t.web.getScrollX(), -t.web.getScrollY());
            t.web.draw(c);
            t.thumb = b;
        } catch (Throwable ignored) {
        }
    }

    private void showTabs() {
        hideKeyboard();
        captureThumb(current);
        tabsOverlay.removeAllViews();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        tabsOverlay.addView(col, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(12), dp(8), dp(4), dp(8));
        TextView tabN = Ui.text(this, "Panely " + tabs.size(), 15, Ui.TEXT);
        tabN.setPadding(dp(14), dp(8), dp(14), dp(8));
        tabN.setBackground(Ui.edged(this, Ui.RAL7021, dp(18)));
        head.addView(tabN);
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
        fill[0] = () -> {
            grid.removeAllViews();
            tabN.setText("Panely " + tabs.size());
            LinearLayout row = null;
            for (Tab t : tabs) {
                if (row == null || row.getChildCount() == 2) {
                    row = new LinearLayout(this);
                    grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
                }
                row.addView(tabCard(t, fill[0]), cardParams());
            }
            if (row != null && row.getChildCount() == 1) row.addView(new View(this), cardParams());
        };
        closeAll.setOnClickListener(v -> {
            for (Tab t : new ArrayList<>(tabs)) {
                tabs.remove(t);
                webHolder.removeView(t.web);
                t.web.destroy();
            }
            current = null;
            tabsOverlay.setVisibility(View.GONE);
            switchTo(newTab(HOME));
        });
        fill[0].run();

        TextView add = Ui.text(this, "+  Nový panel", 16, Ui.TEXT);
        add.setGravity(Gravity.CENTER);
        add.setPadding(0, dp(14), 0, dp(14));
        add.setBackground(Ui.edged(this, Ui.RAL7021, dp(24)));
        add.setOnClickListener(v -> {
            switchTo(newTab(HOME));
            tabsOverlay.setVisibility(View.GONE);
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.setMargins(dp(16), dp(8), dp(16), dp(16));
        col.addView(add, alp);
        tabsOverlay.setVisibility(View.VISIBLE);
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(5), dp(5), dp(5), dp(5));
        return lp;
    }

    private View tabCard(Tab t, Runnable refresh) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = Ui.edged(this, Ui.RAL7021, dp(16));
        if (t == current) bg.setStroke(dp(2), Ui.TEXT);
        card.setBackground(bg);
        card.setClipToOutline(true);
        card.setPadding(dp(2), dp(2), dp(2), dp(2));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(2), 0, 0);
        Bitmap ic = t.home() ? null : Store.get(this).icon(Uri.parse(t.url).getHost());
        if (ic != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(ic);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(16), dp(16));
            ilp.rightMargin = dp(6);
            top.addView(iv, ilp);
        }
        String title = t.home() ? "Úvodní stránka" : (t.title.isEmpty() ? displayUrl(t.url) : t.title);
        top.addView(Ui.line(this, title, 13, Ui.TEXT), new LinearLayout.LayoutParams(0, -2, 1f));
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
        shot.setBackground(Ui.round(0xFF25282A, dp(12)));
        shot.setClipToOutline(true);
        ImageView iv = new ImageView(this);
        if (t.thumb != null && !t.home()) {
            iv.setImageBitmap(t.thumb);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            shot.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        } else {
            iv.setImageResource(t.home() ? R.drawable.ic_add : R.drawable.ic_public);
            iv.setColorFilter(Ui.TEXT);
            shot.addView(iv, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        }
        card.addView(shot, new LinearLayout.LayoutParams(-1, dp(190)));
        card.setOnClickListener(v -> {
            switchTo(t);
            tabsOverlay.setVisibility(View.GONE);
        });
        // tah do strany = zavřít panel
        float[] down = new float[2];
        boolean[] sw = {false};
        card.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    down[0] = ev.getRawX();
                    down[1] = ev.getRawY();
                    sw[0] = false;
                    return false;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - down[0], dy = ev.getRawY() - down[1];
                    if (!sw[0] && Math.abs(dx) > dp(16) && Math.abs(dx) > 1.5f * Math.abs(dy)) {
                        sw[0] = true;
                        v.setPressed(false);
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (!sw[0]) return false;
                    v.setTranslationX(dx);
                    v.setAlpha(1f - Math.min(0.8f, Math.abs(dx) / v.getWidth()));
                    return true;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL: {
                    if (!sw[0]) return false;
                    sw[0] = false;
                    float dx = ev.getRawX() - down[0];
                    if (ev.getActionMasked() == android.view.MotionEvent.ACTION_UP && Math.abs(dx) > v.getWidth() * 0.35f) {
                        v.animate().translationX(dx > 0 ? v.getWidth() * 1.2f : -v.getWidth() * 1.2f).alpha(0f).setDuration(150)
                                .withEndAction(() -> {
                                    closeTab(t);
                                    if (tabsOverlay.getVisibility() == View.VISIBLE) refresh.run();
                                });
                    } else {
                        v.animate().translationX(0).alpha(1f).setDuration(150).withEndAction(null);
                    }
                    return true;
                }
            }
            return false;
        });
        return card;
    }

    /** Vodorovný tah po adresním řádku přepne panel (doleva = další, doprava = předchozí). */
    private boolean onUrlTouch(View v, android.view.MotionEvent ev) {
        if (urlField.hasFocus()) return false;
        float x = ev.getRawX(), y = ev.getRawY();
        switch (ev.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                swipeDownX = x;
                swipeDownY = y;
                swiping = false;
                return false;
            case android.view.MotionEvent.ACTION_MOVE: {
                float dx = x - swipeDownX;
                if (!swiping) {
                    if (tabs.size() < 2 || Math.abs(dx) < dp(16) || Math.abs(dx) < 2 * Math.abs(y - swipeDownY)) return false;
                    swiping = true;
                    urlField.cancelLongPress();
                    android.view.MotionEvent cancel = android.view.MotionEvent.obtain(ev);
                    cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                    urlField.onTouchEvent(cancel);
                    cancel.recycle();
                }
                int i = tabs.indexOf(current);
                boolean edge = (dx < 0 && i >= tabs.size() - 1) || (dx > 0 && i <= 0);
                urlField.setTranslationX(edge ? dx / 4 : dx);
                urlField.setAlpha(1f - Math.min(0.6f, Math.abs(dx) / urlField.getWidth()));
                return true;
            }
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL: {
                if (!swiping) return false;
                swiping = false;
                float dx = x - swipeDownX;
                int i = tabs.indexOf(current) + (dx < 0 ? 1 : -1);
                int w = urlField.getWidth();
                if (ev.getActionMasked() == android.view.MotionEvent.ACTION_UP && Math.abs(dx) > w / 4f && i >= 0 && i < tabs.size()) {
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

    // ------------------------------------------------------------------ záložky

    private void showBookmarks() {
        Store st = Store.get(this);
        LinearLayout c = card();
        if (st.bookmarks.isEmpty()) {
            TextView e = Ui.text(this, "Žádné záložky. Přidáš je hvězdičkou v menu u adresy webu, nebo je importuj v Nastavení (soubor HTML z Firefoxu, Chromu…).",
                    14, Ui.TEXT_DIM);
            e.setPadding(dp(14), dp(12), dp(14), dp(12));
            c.addView(e);
        }
        String folder = null;
        for (Store.Bookmark it : st.sortedBookmarks()) {
            if (!it.folder.equals(folder)) {
                folder = it.folder;
                if (!folder.isEmpty()) {
                    LinearLayout fh = new LinearLayout(this);
                    fh.setGravity(Gravity.CENTER_VERTICAL);
                    fh.setPadding(dp(14), dp(12), dp(14), dp(4));
                    ImageView fi = new ImageView(this);
                    fi.setImageResource(R.drawable.ic_folder);
                    fi.setColorFilter(Ui.TEXT_DIM);
                    fh.addView(fi, new LinearLayout.LayoutParams(dp(18), dp(18)));
                    TextView ft = Ui.line(this, folder, 13, Ui.TEXT_DIM);
                    ft.setPadding(dp(8), 0, 0, 0);
                    fh.addView(ft);
                    c.addView(fh);
                }
            }
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.VERTICAL);
            r.setPadding(dp(14), dp(8), dp(14), dp(8));
            r.addView(Ui.line(this, it.title, 14, Ui.TEXT));
            r.addView(Ui.line(this, displayUrl(it.url), 12, Ui.TEXT_DIM));
            r.setOnClickListener(v -> {
                if (popup != null) popup.dismiss();
                load(current, it.url);
            });
            r.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this).setTitle(it.title)
                        .setItems(new String[]{"Otevřít v novém panelu", "Do Rychlého přístupu", "Smazat záložku"}, (d, w) -> {
                            if (w == 0) {
                                if (popup != null) popup.dismiss();
                                switchTo(newTab(it.url));
                            } else if (w == 1) {
                                if (!st.isFav(it.url)) st.toggleFav(it.title, it.url);
                                updateHome();
                                toast("V Rychlém přístupu");
                            } else {
                                st.removeBookmark(it);
                                c.removeView(r);
                            }
                        }).show();
                return true;
            });
            c.addView(r);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(c);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Ui.text(this, "Záložky · podržením další volby", 12, Ui.TEXT_DIM));
        box.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        Dialog d = sheet(box);
        Window w = d.getWindow();
        if (w != null) w.setLayout(-1, (int) (getResources().getDisplayMetrics().heightPixels * 0.75));
    }

    private TextView button(String text, Runnable r) {
        TextView b = Ui.text(this, text, 15, Ui.TEXT);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setBackground(Ui.edged(this, Ui.RAL7021, dp(14)));
        b.setOnClickListener(v -> {
            if (popup != null) popup.dismiss();
            r.run();
        });
        return b;
    }

    // ------------------------------------------------------------------ správce hesel

    private Runnable pendingSave;
    private TextView fillChip;
    private final Runnable hideChip = this::hideFillChip;

    private static String hostOf(String url) {
        try {
            String h = Uri.parse(url).getHost();
            return h == null ? null : h.toLowerCase(java.util.Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }

    /** Přihlášení odeslané stránkou: po chvilce (poslední hodnoty) nabídnout uložení. */
    private void offerSave(Tab t, String user, String pass) {
        if (!Prefs.pwSave(this)) return;
        String host = hostOf(t.pageUrl);
        if (host == null || Vault.get(this).never().contains(host)) return;
        String u = user == null ? "" : user.trim();
        if (u.isEmpty() && t.lastUser != null && System.currentTimeMillis() - t.lastUserAt < 10 * 60 * 1000) u = t.lastUser;
        String name = u;
        if (pendingSave != null) main.removeCallbacks(pendingSave);
        pendingSave = () -> {
            pendingSave = null;
            Vault v = Vault.get(this);
            // bez zámku jde hned poznat, že je heslo už uložené
            if (!v.lockOn() || v.unlocked()) {
                try {
                    for (Vault.Login l : v.forHost(host)) {
                        if (l.host.equals(host) && l.user.equals(name) && l.pass.equals(pass)) return;
                    }
                } catch (Exception ignored) {
                }
            }
            showSave(host, name, pass);
        };
        main.postDelayed(pendingSave, 1200);
    }

    private void showSave(String host, String user, String pass) {
        if (isFinishing()) return;
        LinearLayout c = card();
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView key = new ImageView(this);
        key.setImageResource(R.drawable.ic_key);
        key.setColorFilter(Ui.TEXT);
        head.addView(key, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView title = Ui.text(this, "Uložit heslo?", 18, Ui.TEXT);
        title.setPadding(dp(12), 0, 0, 0);
        head.addView(title);
        c.addView(head);
        TextView info = Ui.text(this, displayUrl(host) + "\n" + (user.isEmpty() ? "(bez jména)" : user) + "\n"
                + "••••••••", 15, Ui.TEXT_DIM);
        info.setPadding(0, dp(10), 0, dp(4));
        c.addView(info);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(46));
        bp.topMargin = dp(8);
        c.addView(button("Uložit", () -> Auth.run(this, "Uložit heslo pro " + host, () -> {
            int r = Vault.get(this).put(host, user, pass);
            toast(r == 0 ? "Heslo už je uložené" : r == 1 ? "Heslo uloženo" : "Heslo změněno");
        }, null)), bp);
        LinearLayout row = new LinearLayout(this);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        hp.setMargins(0, dp(8), dp(4), 0);
        row.addView(button("Nikdy tady", () -> {
            Vault.get(this).setNever(host, true);
            toast("Na " + host + " se hesla nebudou nabízet k uložení");
        }), hp);
        LinearLayout.LayoutParams hp2 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        hp2.setMargins(dp(4), dp(8), 0, 0);
        row.addView(button("Teď ne", () -> { }), hp2);
        c.addView(row);
        sheet(c);
    }

    /** Klepnutí do pole přihlášení: když jsou pro web uložená hesla, ukáže nahoře „Vyplnit přihlášení“. */
    private void offerFill(Tab t) {
        if (t != current || popup != null) return;
        String host = hostOf(t.pageUrl);
        if (host == null || !Vault.get(this).hasFor(host)) return;
        if (fillChip == null) {
            fillChip = Ui.text(this, "", 15, Ui.TEXT);
            fillChip.setGravity(Gravity.CENTER_VERTICAL);
            fillChip.setCompoundDrawablePadding(dp(10));
            android.graphics.drawable.Drawable d = getDrawable(R.drawable.ic_key);
            if (d != null) {
                d = d.mutate();
                d.setTint(Ui.TEXT);
                d.setBounds(0, 0, dp(22), dp(22));
                fillChip.setCompoundDrawables(d, null, null, null);
            }
            fillChip.setPadding(dp(16), dp(10), dp(18), dp(10));
            fillChip.setBackground(Ui.edged(this, Ui.RAL7021, dp(22)));
            fillChip.setElevation(dp(6));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(10);
            webHolder.addView(fillChip, lp);
        }
        fillChip.setText("Vyplnit přihlášení");
        fillChip.setOnClickListener(v -> {
            hideFillChip();
            fill(t, host);
        });
        fillChip.setVisibility(View.VISIBLE);
        fillChip.bringToFront();
        main.removeCallbacks(hideChip);
        main.postDelayed(hideChip, 15000);
    }

    private void hideFillChip() {
        if (fillChip != null) fillChip.setVisibility(View.GONE);
        main.removeCallbacks(hideChip);
    }

    private void fill(Tab t, String host) {
        Auth.run(this, "Vyplnit přihlášení na " + host, () -> {
            List<Vault.Login> list = Vault.get(this).forHost(host);
            if (list.isEmpty()) {
                toast("Pro " + host + " není uložené žádné heslo");
                return;
            }
            if (list.size() == 1) {
                fillWith(t, host, list.get(0));
                return;
            }
            String[] names = new String[list.size()];
            for (int i = 0; i < names.length; i++) {
                Vault.Login l = list.get(i);
                names[i] = (l.user.isEmpty() ? "(bez jména)" : l.user) + (l.host.equals(host) ? "" : "  ·  " + l.host);
            }
            new AlertDialog.Builder(this).setTitle("Přihlásit jako")
                    .setItems(names, (d, w) -> fillWith(t, host, list.get(w)))
                    .show();
        }, null);
    }

    private static final String FILL_JS = "(function(H,U,P){if(location.hostname!==H)return false;"
            + "var vis=function(e){var r=e.getBoundingClientRect();return r.width>0&&r.height>0};"
            + "var set=function(e,v){try{Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(e,v)}catch(x){e.value=v}"
            + "e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}))};"
            + "var tl=function(e){var t=(e.type||'text').toLowerCase();return t==='text'||t==='email'||t==='tel'};"
            + "var a=document.activeElement;var pws=Array.prototype.filter.call(document.querySelectorAll('input[type=password]'),vis);"
            + "var pw=a&&a.tagName==='INPUT'&&(a.type||'').toLowerCase()==='password'?a:(pws[0]||null);var user=null;"
            + "if(pw){var ins=(pw.form||document).querySelectorAll('input');for(var i=0;i<ins.length;i++){var e=ins[i];if(e===pw)break;if(tl(e)&&vis(e))user=e}}"
            + "else if(a&&a.tagName==='INPUT'&&tl(a))user=a;else user=document.querySelector('input[autocomplete~=username],input[type=email]');"
            + "if(user&&U&&!user.readOnly&&!user.disabled)set(user,U);if(pw&&P)set(pw,P);if(pw)pw.focus();return !!(pw||user)})";

    private void fillWith(Tab t, String host, Vault.Login l) {
        if (t.web == null) return;
        String js = FILL_JS + "(" + org.json.JSONObject.quote(host) + "," + org.json.JSONObject.quote(l.user) + ","
                + org.json.JSONObject.quote(l.pass) + ")";
        t.web.evaluateJavascript(js, v -> {
            if (!"true".equals(v)) toast("Pole pro přihlášení se nenašlo");
        });
        Vault.get(this).used(l);
    }

    /**
     * Diagnostika blokování na tomhle panelu: co se zablokovalo a kterým pravidlem (klepnutím doménu
     * na webu povolíš), Prozkoumat místo (co schovává prvek), na X i záznam No ads X. Vše jen v telefonu.
     */
    private void showDiag() {
        Tab t = current;
        String host = Uri.parse(t.url).getHost();
        boolean x = isX(t.url);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Ui.text(this, "Zablokované požadavky na panelu (nejnovější nahoře) – klepnutím doménu na tomhle webu povolíš. "
                + "Prozkoumat místo ukáže, co na stránce schovává prvek nebo proč chybí obrázek.", 12, Ui.TEXT_DIM));
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        if (host != null) {
            for (String d : Sites.allowed(this, host)) {
                TextView r = Ui.text(this, "✓ povoleno: " + d + "  (klepni = zase blokovat)", 13, Ui.TEXT);
                r.setPadding(dp(4), dp(8), dp(4), dp(8));
                r.setOnClickListener(v -> {
                    Sites.setAllowed(this, host, d, false);
                    if (popup != null) popup.dismiss();
                    t.web.reload();
                    toast(d + " se na " + host + " zase blokuje");
                });
                list.addView(r);
            }
        }
        java.util.List<java.util.Map.Entry<String, String>> blocked;
        synchronized (t.blocked) {
            blocked = new java.util.ArrayList<>(t.blocked.entrySet());
        }
        java.util.Collections.reverse(blocked);
        StringBuilder copy = new StringBuilder();
        int n = 0;
        for (java.util.Map.Entry<String, String> e : blocked) {
            String u = e.getKey();
            copy.append(u).append("\n   ").append(e.getValue()).append('\n');
            if (n++ >= 150) continue;
            String rh = Uri.parse(u).getHost();
            String path = Uri.parse(u).getPath();
            if (path != null && path.length() > 50) path = path.substring(0, 50) + "…";
            TextView r = Ui.text(this, rh + (path == null ? "" : path) + "\n   " + e.getValue(), 12, Ui.TEXT);
            r.setTypeface(Typeface.MONOSPACE);
            r.setPadding(dp(4), dp(6), dp(4), dp(6));
            if (host != null && rh != null) r.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle("Povolit " + rh + "?")
                    .setMessage("Na " + host + " se požadavky na " + rh + " přestanou blokovat. Zrušit jde tady v diagnostice.")
                    .setPositiveButton("Povolit", (dd, w) -> {
                        Sites.setAllowed(this, host, rh, true);
                        if (popup != null) popup.dismiss();
                        t.web.reload();
                    })
                    .setNegativeButton("Zrušit", null)
                    .show());
            list.addView(r);
        }
        if (blocked.isEmpty()) list.addView(Ui.text(this, "Na tomhle panelu se zatím nic nezablokovalo.", 13, Ui.TEXT));
        if (Diag.size() > 0) {
            TextView h = Ui.text(this, x ? "No ads X a Prozkoumat místo:" : "Prozkoumat místo:", 13, Ui.TEXT_DIM);
            h.setPadding(0, dp(12), 0, dp(4));
            list.addView(h);
            TextView log = Ui.text(this, Diag.text(), 12, Ui.TEXT);
            log.setTextIsSelectable(true);
            log.setTypeface(Typeface.MONOSPACE);
            log.setPadding(dp(4), 0, dp(4), dp(8));
            list.addView(log);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        LinearLayout.LayoutParams svp = new LinearLayout.LayoutParams(-1, 0, 1f);
        svp.topMargin = dp(8);
        box.addView(sv, svp);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-1, dp(46));
        ip.setMargins(dp(3), dp(10), dp(3), 0);
        box.addView(button("Prozkoumat místo na stránce", () -> {
            t.web.evaluateJavascript(asset("inspect.js"), null);
            toast("Klepni na místo na stránce, pak otevři diagnostiku znovu");
        }), ip);
        LinearLayout btns = new LinearLayout(this);
        btns.setPadding(0, dp(10), 0, 0);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        bp.setMargins(dp(3), 0, dp(3), 0);
        if (x) btns.addView(button("Ukázat schované", () -> {
            if (popup != null) popup.dismiss();
            t.web.evaluateJavascript("(function(){var c=document.documentElement.classList;c.toggle('pb-show');return c.contains('pb-show');})()",
                    v -> toast("true".equals(v) ? "Schované reklamy jsou vidět průhledně s důvodem" : "Reklamy zase schované"));
        }), bp);
        btns.addView(button("Kopírovat", () -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("PNet Lite diagnostika",
                    t.url + "\n\nZABLOKOVÁNO:\n" + copy + "\nZÁZNAM:\n" + Diag.text()));
            toast("Zkopírováno");
        }), new LinearLayout.LayoutParams(bp));
        btns.addView(button("Vymazat", () -> {
            Diag.clear();
            synchronized (t.blocked) {
                t.blocked.clear();
            }
            toast("Diagnostika smazána");
        }), new LinearLayout.LayoutParams(bp));
        box.addView(btns);
        Dialog d = sheet(box);
        Window w = d.getWindow();
        if (w != null) w.setLayout(-1, (int) (getResources().getDisplayMetrics().heightPixels * 0.8));
    }

    private void showHistory() {
        List<Store.Item> list = Store.get(this).history;
        if (list.isEmpty()) {
            toast("Historie je prázdná");
            return;
        }
        LinearLayout c = card();
        int n = Math.min(list.size(), 200);
        for (int i = 0; i < n; i++) {
            Store.Item it = list.get(i);
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.VERTICAL);
            r.setPadding(dp(14), dp(8), dp(14), dp(8));
            r.addView(Ui.line(this, it.title, 14, Ui.TEXT));
            r.addView(Ui.line(this, displayUrl(it.url), 12, Ui.TEXT_DIM));
            r.setOnClickListener(v -> {
                if (popup != null) popup.dismiss();
                load(current, it.url);
            });
            r.setOnLongClickListener(v -> {
                Store.get(this).removeHistory(it);
                c.removeView(r);
                return true;
            });
            c.addView(r);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(c);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Ui.text(this, "Podržením položku smažeš.", 12, Ui.TEXT_DIM));
        box.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout btns = new LinearLayout(this);
        btns.setPadding(0, dp(10), 0, 0);
        btns.addView(button("Vymazat historii", () -> {
            Store.get(this).clearHistory();
            toast("Historie smazána");
        }), new LinearLayout.LayoutParams(-1, dp(46)));
        box.addView(btns);
        Dialog d = sheet(box);
        Window w = d.getWindow();
        if (w != null) w.setLayout(-1, (int) (getResources().getDisplayMetrics().heightPixels * 0.75));
    }

    /** Stránka přeložená Googlem (proxy translate.goog). */
    private static boolean isTranslated(String url) {
        String h = url == null ? null : Uri.parse(url).getHost();
        return h != null && h.endsWith(".translate.goog");
    }

    /** Překlad do češtiny přes Google Překladač (adresa stránky jde Googlu); znovu = původní stránka. */
    private void translate(Tab t) {
        if (isTranslated(t.url)) {
            Uri u = Uri.parse(t.url);
            String h = u.getHost();
            String orig = h.substring(0, h.length() - ".translate.goog".length()).replace("--", "\u0000").replace('-', '.').replace("\u0000", "-");
            Uri.Builder b = new Uri.Builder().scheme("https").authority(orig).encodedPath(u.getEncodedPath());
            for (String k : u.getQueryParameterNames()) {
                if (k.startsWith("_x_tr_")) continue;
                for (String v : u.getQueryParameters(k)) b.appendQueryParameter(k, v);
            }
            if (u.getEncodedFragment() != null) b.encodedFragment(u.getEncodedFragment());
            t.web.loadUrl(b.build().toString());
            return;
        }
        t.web.loadUrl("https://translate.google.com/translate?sl=auto&tl=cs&hl=cs&u=" + Uri.encode(t.url));
    }

    private void printPdf() {
        PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
        String name = current.title.isEmpty() ? displayUrl(current.url) : current.title;
        pm.print(name, current.web.createPrintDocumentAdapter(name), new PrintAttributes.Builder().build());
    }

    private void addToHome(Tab t) {
        android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) {
            toast("Spouštěč neumí přidat zástupce");
            return;
        }
        String url = t.url;
        String host = Uri.parse(url).getHost();
        String title = t.title == null || t.title.isEmpty() ? displayUrl(url) : t.title;
        int size = 288;
        Bitmap icon = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(icon);
        c.drawColor(Ui.RAL7021);
        Bitmap fav = Store.get(this).icon(host);
        if (fav != null) {
            int s = 120;
            c.drawBitmap(fav, null, new android.graphics.Rect((size - s) / 2, (size - s) / 2, (size + s) / 2, (size + s) / 2),
                    new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        } else {
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setColor(Ui.TEXT);
            p.setTextSize(110);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            String base = host == null ? "?" : (host.startsWith("www.") ? host.substring(4) : host);
            c.drawText(base.isEmpty() ? "?" : base.substring(0, 1).toUpperCase(), size / 2f, size / 2f + 38, p);
        }
        Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setClass(this, MainActivity.class);
        android.content.pm.ShortcutInfo info = new android.content.pm.ShortcutInfo.Builder(this, "web-" + url.hashCode())
                .setShortLabel(title.length() > 24 ? title.substring(0, 24) : title)
                .setLongLabel(title)
                .setIcon(android.graphics.drawable.Icon.createWithAdaptiveBitmap(icon))
                .setIntent(open)
                .build();
        sm.requestPinShortcut(info, null);
    }

    // ------------------------------------------------------------------ hledání na stránce

    private void openFind() {
        bottomBar.animate().cancel();
        bottomBar.setTranslationY(0);
        barHidden = false;
        layoutWeb();
        toolbar.setVisibility(View.GONE);
        hideSuggestions();
        findBar.setVisibility(View.VISIBLE);
        findField.setText("");
        findCount.setText("");
        current.web.setFindListener((active, total, done) -> {
            if (done) findCount.setText(total == 0 ? "0/0" : (active + 1) + "/" + total);
        });
        findField.requestFocus();
        showKeyboardWhenFocused(findField);
        applyBarVisibility();
    }

    /**
     * Klávesnice pro pole. Po zavření menu okno aplikace ještě nemusí mít fokus a Android by
     * klávesnici odmítl (hledání na stránce zůstalo bez klávesnice) – počká se na fokus okna.
     */
    private void showKeyboardWhenFocused(EditText f) {
        Runnable show = () -> {
            if (!f.hasFocus()) return;
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.showSoftInput(f, InputMethodManager.SHOW_IMPLICIT);
        };
        if (f.hasWindowFocus()) {
            f.post(show);
            return;
        }
        f.getViewTreeObserver().addOnWindowFocusChangeListener(new android.view.ViewTreeObserver.OnWindowFocusChangeListener() {
            @Override
            public void onWindowFocusChanged(boolean has) {
                if (!has) return;
                f.getViewTreeObserver().removeOnWindowFocusChangeListener(this);
                f.post(show);
            }
        });
    }

    private void closeFind() {
        if (findBar.getVisibility() != View.VISIBLE) return;
        if (current != null) current.web.clearMatches();
        findBar.setVisibility(View.GONE);
        toolbar.setVisibility(View.VISIBLE);
        hideKeyboard();
        applyBarVisibility();
    }

    // ------------------------------------------------------------------ Zpět

    private void handleBack() {
        if (popup != null) {
            popup.dismiss();
        } else if (customView != null) {
            exitCustomView();
        } else if (tabsOverlay.getVisibility() == View.VISIBLE) {
            tabsOverlay.setVisibility(View.GONE);
        } else if (findBar.getVisibility() == View.VISIBLE) {
            closeFind();
        } else if (urlField.hasFocus()) {
            hideKeyboard();
            urlField.clearFocus();
        } else if (current == null) {
            moveTaskToBack(true);
        } else if (!current.home() && current.web.canGoBack()) {
            current.web.goBack();
        } else if (!current.home() && current.fromHome) {
            goHome(current);
        } else if (current.external) {
            closeTab(current);
            moveTaskToBack(true);
        } else if (current.home() && tabs.size() == 1) {
            moveTaskToBack(true);
        } else {
            closeTab(current);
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
        if (intent == null) return false;
        String url = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            url = intent.getData().toString();
        } else if (Intent.ACTION_WEB_SEARCH.equals(intent.getAction())) {
            String q = intent.getStringExtra("query");
            if (q != null) url = Prefs.searchUrl(this, q);
        }
        setIntent(new Intent());
        if (url == null) return false;
        Tab t = newTab(url);
        t.external = true;
        switchTo(t);
        return true;
    }
}
