package cz.peki.web;

import android.app.Activity;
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
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.Autocomplete;
import org.mozilla.geckoview.BasicSelectionActionDelegate;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoViewPrintDocumentAdapter;
import org.mozilla.geckoview.MediaSession;
import org.mozilla.geckoview.StorageController;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebExtensionController;
import org.mozilla.geckoview.WebRequestError;
import org.mozilla.geckoview.WebResponse;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hlavní okno prohlížeče. Jádro je GeckoView (Firefox). Rozložení podle Waterfoxu pro Android:
 * adresní řádek dole, vedle počítadlo panelů a menu.
 */
public class BrowserActivity extends Activity {
    static final String ACTION_OPEN = "cz.peki.web.OPEN";
    static final String EXTRA_URL = "url";

    private static final String HOME = "about:blank";
    private static final int REQ_FILE = 1;
    private static final int REQ_HISTORY = 2;
    private static final int REQ_QR = 41;
    private ImageView qrButton;
    private static final int REQ_BOOKMARKS = 3;
    private static final int REQ_DOWNLOADS = 5;

    /** Jeden panel = jedna GeckoSession (vytvoří se až při prvním zobrazení). */
    private static final class Tab {
        GeckoSession session;
        String url;                 // aktuální (nebo čekající) adresa
        String title;
        boolean desktop;
        boolean external;           // otevřený jinou aplikací – Zpět na začátku ho zavře a vrátí se tam
        Tab parent;                 // panel, ze kterého vznikl (target=_blank)
        boolean priv;               // anonymní panel (nic se neukládá)
        boolean canBack, canForward;
        int progress = 100;
        String pageHost;
        String upgradedHost;        // host, u kterého jsme přešli z http na https (kvůli případné chybě)
        Bitmap thumb;               // náhled pro mřížku panelů
        int scrollY;
        MediaSession media;
        boolean playing;
        String mediaTitle, mediaArtist;
        double mediaDuration;
        boolean fromHome;           // web otevřený z úvodní stránky – Zpět na začátku historie vede zpátky na ni
        boolean started;            // už začala načítat skutečná stránka (ne úvodní about:blank)
        int histIndex = -1, histSize; // poslední stav historie od Gecka
        boolean homeExpected;       // úvodní stránka se načítá schválně (goHome / Zpět na ni v historii)
        String docLang;             // jazyk stránky (rozpozná Gecko)
        boolean translated;         // stránka je přeložená
        String state;               // historie panelu od Gecka (JSON) – pro obnovení po restartu
        final Map<String, WebExtension.Action> actions = new HashMap<>();

        String url() {
            return url;
        }
    }

    private final List<Tab> tabs = new ArrayList<>();
    private Tab current;

    private GeckoRuntime runtime;
    private WebExtensionController controller;
    private Helper helper;
    private SharedPreferences prefs;
    private HistoryDb history;

    private FrameLayout frame;
    private FrameLayout webHolder;
    private PGeckoView view;
    private ProgressBar progress;
    private LinearLayout suggestBox;
    private LinearLayout toolbar;
    private EditText urlField;
    private TextView tabsButton;
    private LinearLayout findBar;
    private EditText findField;
    private TextView findCount;
    private FrameLayout tabsOverlay;
    private android.app.Dialog popup;

    // skrývání lišty při rolování
    private boolean barHidden;
    private int scrollAcc;

    // tah po adresním řádku = přepnutí panelu
    private float swipeDownX, swipeDownY;
    private boolean swiping;

    // video na celou obrazovku
    private boolean fullScreen;
    private boolean pipPending;

    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("browser", MODE_PRIVATE);
        history = HistoryDb.get(this);
        runtime = Gecko.runtime(this);
        controller = runtime.getWebExtensionController();
        helper = Helper.get(this);
        helper.start(runtime);
        AdFilters.get(this).start();
        runtime.setAutocompleteStorageDelegate(new Logins());
        buildUi();

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }

        Addons.setTop(this);
        refreshExtensions();

        loadPrefs();
        if (Prefs.restoreTabs(this)) restoreSession();
        if (!handleIntent(getIntent()) && tabs.isEmpty()) {
            switchTo(newTab(HOME));
        }
        if (isHome(current)) focusUrl();
        showLastCrash();
        clearUploads();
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
                .setTitle("PNet minule spadl")
                .setView(sv)
                .setPositiveButton("Kopírovat", (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("PNet pád", report));
                    Toast.makeText(this, "Zkopírováno", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Zavřít", null)
                .show();
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        frame = new FrameLayout(this);
        frame.setBackgroundColor(Ui.RAL7015);

        // lišta úplně dole (jako Quetta), stránka končí nad ní; při rolování lišta zajíždí s prstem
        webHolder = new FrameLayout(this);
        webHolder.setBackgroundColor(0xFFFFFFFF);
        frame.addView(webHolder, new FrameLayout.LayoutParams(-1, -1));
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setBackgroundColor(Ui.RAL7015);
        bottomBar.setClickable(true);
        frame.addView(bottomBar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        bottomBar.animate().setUpdateListener(a -> layoutWeb());
        LinearLayout root = bottomBar;

        view = new PGeckoView(this);
        view.setTouchHook(new PGeckoView.TouchHook() {
            @Override
            public void onTouch(MotionEvent ev) {
                onWebTouch(ev);
            }

            @Override
            public void onPullAllowed(boolean allowed) {
                if (pullAllowed == 0) pullAllowed = allowed ? 1 : -1;
            }
        });
        view.addOnLayoutChangeListener((v, l, t2, r, b, ol, ot, or, ob) -> edgeExclusion(v));
        webHolder.addView(view, new FrameLayout.LayoutParams(-1, -1));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(Ui.TEXT));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x00000000));
        progress.setVisibility(View.GONE);
        homeView = new ScrollView(this);
        homeView.setBackgroundColor(Ui.RAL7015);
        homeView.setFillViewport(true);
        homeView.setClipToPadding(false);
        homeView.setVisibility(View.GONE);
        webHolder.addView(homeView, new FrameLayout.LayoutParams(-1, -1));

        // návrhy z historie při psaní adresy
        suggestBox = new LinearLayout(this);
        suggestBox.setOrientation(LinearLayout.VERTICAL);
        suggestBox.setBackgroundColor(Ui.RAL7021);
        suggestBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(dp(8), dp(8), dp(8), 0);
        root.addView(suggestBox, slp);

        // --- spodní lišta: jeden řádek – zpět, štít, doména, panely, menu
        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        toolbar.setPadding(dp(8), dp(6), dp(8), dp(6));
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout unit = new LinearLayout(this);
        unit.setOrientation(LinearLayout.VERTICAL);
        unit.setBackground(Ui.edged(BrowserActivity.this, Ui.RAL7021, dp(26)));
        // načítání: tenká čára nahoře v celku lišty
        LinearLayout.LayoutParams plp0 = new LinearLayout.LayoutParams(-1, dp(2));
        plp0.setMargins(dp(20), dp(2), dp(20), -dp(2));
        unit.addView(progress, plp0);
        toolbar.addView(unit, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setOrientation(LinearLayout.HORIZONTAL);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        urlRow.setPadding(dp(4), 0, dp(4), 0);
        unit.addView(urlRow, new LinearLayout.LayoutParams(-1, dp(52)));

        navBack = icon(R.drawable.ic_arrow_back, Ui.TEXT);
        navBack.setContentDescription("Zpět");
        navBack.setOnClickListener(v -> handleBack());
        urlRow.addView(navBack, new LinearLayout.LayoutParams(dp(48), dp(48)));

        // štít = nastavení tohohle webu
        navShield = icon(R.drawable.ic_shield, Ui.TEXT);
        navShield.setContentDescription("Nastavení webu");
        navShield.setOnClickListener(v -> {
            if (current == null || isHome(current) || current.pageHost == null) return;
            siteSettings(current, current.pageHost);
        });
        urlRow.addView(navShield, new LinearLayout.LayoutParams(dp(44), dp(48)));

        urlField = new EditText(this);
        urlField.setSingleLine(true);
        urlField.setTextSize(17);
        urlField.setTextColor(Ui.TEXT);
        urlField.setHintTextColor(Ui.TEXT_DIM);
        urlField.setHint("Hledat nebo zadat adresu");
        urlField.setGravity(Gravity.CENTER);
        urlField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlField.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        urlField.setSelectAllOnFocus(true);
        urlField.setPadding(dp(8), dp(10), dp(8), dp(10));
        urlField.setOnEditorActionListener((v, id, ev) -> {
            boolean enter = ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN;
            if (id == EditorInfo.IME_ACTION_GO || enter) {
                go(urlField.getText().toString());
                return true;
            }
            return false;
        });
        urlField.setOnFocusChangeListener((v, has) -> {
            if (qrButton != null) qrButton.setVisibility(has ? View.VISIBLE : View.GONE);
            navBack.setVisibility(has ? View.GONE : View.VISIBLE);
            navShield.setVisibility(has ? View.GONE : View.VISIBLE);
            urlField.setGravity(has ? Gravity.CENTER_VERTICAL | Gravity.START : Gravity.CENTER);
            urlField.setPadding(dp(has ? 16 : 8), dp(10), dp(has ? 16 : 8), dp(10));
            styleUrl();
            if (has) {
                urlField.setText(isHome(current) ? "" : current.url());
                urlField.selectAll();
                showBar();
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
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(0, -2, 1f);
        ulp.setMargins(dp(4), 0, dp(4), 0);
        urlRow.addView(urlField, ulp);
        // čtečka QR kódů – jen při psaní adresy
        qrButton = icon(R.drawable.ic_qr, Ui.TEXT);
        qrButton.setContentDescription("Načíst QR kód");
        qrButton.setVisibility(View.GONE);
        qrButton.setOnClickListener(v -> startActivityForResult(new Intent(this, QrActivity.class), REQ_QR));
        urlRow.addView(qrButton, new LinearLayout.LayoutParams(dp(44), dp(40)));

        tabsButton = Ui.text(this, "1", 13, Ui.TEXT);
        tabsButton.setGravity(Gravity.CENTER);
        GradientDrawable box = new GradientDrawable();
        box.setCornerRadius(dp(5));
        box.setStroke(dp(2), Ui.TEXT);
        tabsButton.setBackground(box);
        tabsButton.setContentDescription("Panely: 1");
        tabsButton.setOnClickListener(v -> showTabs());
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(26), dp(26));
        tlp.leftMargin = dp(8);
        tlp.rightMargin = dp(8);
        urlRow.addView(tabsButton, tlp);

        ImageView menu = icon(R.drawable.ic_more_vert, Ui.TEXT);
        menu.setContentDescription("Menu");
        menu.setOnClickListener(v -> showMenu());
        urlRow.addView(menu, new LinearLayout.LayoutParams(dp(44), dp(44)));

        // --- hledání na stránce (místo spodní lišty)
        findBar = new LinearLayout(this);
        findBar.setOrientation(LinearLayout.HORIZONTAL);
        findBar.setGravity(Gravity.CENTER_VERTICAL);
        findBar.setBackground(Ui.edged(BrowserActivity.this, Ui.RAL7021, dp(26)));
        findBar.setPadding(dp(6), dp(6), dp(4), dp(6));
        findBar.setVisibility(View.GONE);
        findField = new EditText(this);
        findField.setSingleLine(true);
        findField.setTextSize(15);
        findField.setTextColor(Ui.TEXT);
        findField.setHintTextColor(Ui.TEXT_DIM);
        findField.setHint("Najít na stránce");
        findField.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        findField.setBackground(barBg(false));
        findField.setPadding(dp(16), dp(10), dp(16), dp(10));
        findField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                find(s.toString(), 0);
            }
        });
        findField.setOnEditorActionListener((v, id, ev) -> {
            find(null, 0);
            return true;
        });
        findBar.addView(findField, new LinearLayout.LayoutParams(0, -2, 1f));
        findCount = Ui.text(this, "", 13, Ui.TEXT_DIM);
        findCount.setPadding(dp(10), 0, dp(4), 0);
        findBar.addView(findCount);
        findBar.addView(Ui.iconButton(this, "▲", v -> find(null, GeckoSession.FINDER_FIND_BACKWARDS)));
        findBar.addView(Ui.iconButton(this, "▼", v -> find(null, 0)));
        findBar.addView(Ui.iconButton(this, "✕", v -> closeFind()));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.setMargins(dp(8), dp(6), dp(8), dp(8));
        root.addView(findBar, flp);
        // stránka končí nad lištou – při změně výšky lišty přepočítat
        bottomBar.addOnLayoutChangeListener((v, l, t2, r, b, ol, ot, or, ob) -> {
            if (b - t2 != ob - ot) v.post(this::layoutWeb);
        });

        // --- přehled panelů
        tabsOverlay = new FrameLayout(this);
        tabsOverlay.setBackgroundColor(Ui.RAL7015);
        tabsOverlay.setVisibility(View.GONE);
        tabsOverlay.setClickable(true);

        frame.addView(tabsOverlay, new FrameLayout.LayoutParams(-1, -1));

        setContentView(frame);
        if (Build.VERSION.SDK_INT >= 30) {
            // spodní okraj (navigace systému) si bere lišta, stránka končí nad ní
            getWindow().setDecorFitsSystemWindows(false);
            frame.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets i = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.ime() | android.view.WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, 0);
                bottomBar.setPadding(0, 0, 0, i.bottom);
                tabsOverlay.setPadding(0, 0, 0, i.bottom);
                // s klávesnicí se stránka zkrátí nad ni, ať je vidět pole, do kterého se píše
                int ime = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
                boolean up = ime > 0;
                if (up != imeUp) {
                    imeUp = up;
                    v.post(this::applyBarVisibility);
                }
                imeHeight = ime;
                layoutWeb();
                return android.view.WindowInsets.CONSUMED;
            });
        } else {
            Ui.edgeToEdge(this, frame);
        }
    }

    /** Pozadí adresního řádku: zaoblené s tenkým rámečkem (fialové v anonymním panelu). */
    private GradientDrawable barBg(boolean priv) {
        GradientDrawable d = Ui.round(priv ? 0xFF2A1F45 : 0xFF24272A, dp(20));
        d.setStroke(Math.max(1, dp(1)), priv ? 0xFF6B3FD1 : Ui.FRAME_DIM);
        return d;
    }

    private ImageView navBack, navShield;
    private int imeHeight;
    private boolean barDragged;

    /** Adresní řádek: při psaní zaoblené pole, jinak jen doména (anonymní panel fialově). */
    private void styleUrl() {
        boolean priv = current != null && current.priv;
        urlField.setBackground(urlField.hasFocus() || priv ? barBg(priv) : null);
    }

    /** Anonymní panel: žádné snímky obrazovky ani náhled v přehledu aplikací. */
    private void setSecure(boolean on) {
        if (on) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    }

    /** Zpět jen když je kam; štít jen na webu. */
    private void updateNav() {
        if (navBack == null || current == null) return;
        boolean back = !isHome(current) || current.parent != null || current.external;
        navBack.setAlpha(back ? 1f : 0.3f);
        navShield.setAlpha(isHome(current) ? 0.3f : 1f);
    }

    /** Hvězdička v panelu nástrojů: přidat stránku do vybrané složky oblíbených (nebo odebrat / přesunout). */
    private void bookmarkDialog() {
        Tab t = current;
        if (t == null || isHome(t)) return;
        Bookmarks bm = Bookmarks.get(this);
        String url = t.url();
        String title = t.title == null || t.title.isEmpty() ? displayUrl(url) : t.title;
        Bookmarks.Item existing = bm.byUrl(url);
        List<Bookmarks.Item> folders = bm.folders();
        String[] names = new String[folders.size() + 1];
        for (int i = 0; i < folders.size(); i++) names[i] = folders.get(i).title;
        names[folders.size()] = "+ Nová složka…";
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                .setTitle(existing == null ? "Přidat do oblíbených" : "Přesunout do složky")
                .setItems(names, (d, w) -> {
                    if (w == folders.size()) {
                        newFolderThen(bm, id -> saveBookmark(bm, existing, id, title, url));
                    } else {
                        saveBookmark(bm, existing, folders.get(w).id, title, url);
                    }
                })
                .setNegativeButton("Zrušit", null);
        if (existing != null) {
            b.setNeutralButton("Odebrat", (d, w) -> {
                bm.deleteUrl(url);
                Toast.makeText(this, "Odebráno z oblíbených", Toast.LENGTH_SHORT).show();
                updateNav();
                updateHome();
            });
        }
        b.show();
    }

    private void saveBookmark(Bookmarks bm, Bookmarks.Item existing, long folder, String title, String url) {
        if (existing != null) bm.update(existing.id, existing.title, existing.url, folder);
        else bm.add(folder, title, url);
        Bookmarks.Item f = bm.byId(folder);
        Toast.makeText(this, "Uloženo do: " + (f != null ? f.title : "Oblíbené"), Toast.LENGTH_SHORT).show();
        updateNav();
        updateHome();
    }

    private interface OnFolder {
        void done(long id);
    }

    private void newFolderThen(Bookmarks bm, OnFolder then) {
        EditText name = new EditText(this);
        name.setHint("Název složky");
        name.setSingleLine(true);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(4), dp(20), 0);
        box.addView(name);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Nová složka v Oblíbených")
                .setView(box)
                .setPositiveButton("Vytvořit", (d, w) -> {
                    String n = name.getText().toString().trim();
                    if (!n.isEmpty()) then.done(bm.addFolder(Bookmarks.ROOT, n));
                })
                .setNegativeButton("Zrušit", null)
                .show();
    }

    // ------------------------------------------------------------------ panely

    private Tab newTab(String url) {
        return newTab(url, false);
    }

    private Tab newTab(String url, boolean priv) {
        Tab t = new Tab();
        t.priv = priv;
        t.desktop = Prefs.desktop(this);
        t.url = url == null ? HOME : url;
        tabs.add(t);
        updateTabCount();
        return t;
    }

    /** Nová (neotevřená) session s delegáty panelu. */
    private GeckoSession makeSession(Tab t) {
        GeckoSession s = new GeckoSession(new GeckoSessionSettings.Builder()
                .usePrivateMode(t.priv)
                .userAgentMode(t.desktop ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP : GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(t.desktop ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP : GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build());
        s.setNavigationDelegate(new Nav(t));
        s.setProgressDelegate(new Progress(t));
        s.setContentDelegate(new Content(t));
        s.setPromptDelegate(new Prompts(t));
        s.setPermissionDelegate(new Perms(t));
        s.setHistoryDelegate(new Hist(t));
        s.setScrollDelegate(new GeckoSession.ScrollDelegate() {
            @Override
            public void onScrollChanged(GeckoSession session, int x, int y) {
                int dy = y - t.scrollY;
                t.scrollY = y;
                if (t == current) onPageScroll(y, dy);
            }
        });
        s.setMediaSessionDelegate(new Media(t));
        s.setTranslationsSessionDelegate(new org.mozilla.geckoview.TranslationsController.SessionTranslation.Delegate() {
            @Override
            public void onTranslationStateChange(GeckoSession session,
                    org.mozilla.geckoview.TranslationsController.SessionTranslation.TranslationState state) {
                if (state == null) return;
                if (state.detectedLanguages != null) t.docLang = state.detectedLanguages.docLangTag;
                t.translated = state.requestedTranslationPair != null;
                if (state.error != null && t == current && translating) {
                    translating = false;
                    Toast.makeText(BrowserActivity.this, "Překlad se nepovedl: " + state.error, Toast.LENGTH_LONG).show();
                }
                if (Boolean.TRUE.equals(state.hasVisibleChange)) translating = false;
            }
        });
        s.setSelectionActionDelegate(new Selection(t));
        helper.attach(s);       // obraz v obraze
        t.session = s;
        return s;
    }

    /** Panel bez session (obnovený) dostane session a začne načítat. */
    private void ensure(Tab t) {
        if (t.session != null) return;
        GeckoSession s = makeSession(t);
        s.open(runtime);
        attachExtensions(s);
        // obnovený panel i s historií (Zpět funguje i po restartu)
        GeckoSession.SessionState st = null;
        if (t.state != null) {
            try {
                st = GeckoSession.SessionState.fromString(t.state);
            } catch (Exception ignored) {
            }
            t.state = null;
        }
        if (st != null) {
            t.started = true;
            s.restoreState(st);
        } else if (!isHome(t)) {
            s.loadUri(t.url);
        }
    }

    /** Session otevírá Gecko samo (nové okno, panel z rozšíření) – počkat na otevření. */
    private void whenOpen(GeckoSession s, Runnable r) {
        whenOpen(s, r, 0);
    }

    private void whenOpen(GeckoSession s, Runnable r, int tries) {
        if (s.isOpen()) {
            r.run();
        } else if (tries < 200) {
            main.postDelayed(() -> whenOpen(s, r, tries + 1), 25);
        }
    }

    private Tab tabOf(GeckoSession s) {
        for (Tab t : tabs) if (t.session == s) return t;
        return null;
    }

    private void switchTo(Tab t) {
        if (t == current) return;
        if (current != null && current.session != null && current.session.isOpen()) {
            captureThumb(current);
            current.session.setActive(false);
            controller.setTabActive(current.session, false);
        }
        current = t;
        setSecure(t.priv);
        ensure(t);
        attachView(t);
        progress.setVisibility(t.progress < 100 && !isHome(t) ? View.VISIBLE : View.GONE);
        progress.setProgress(t.progress);
        closeFind();
        mediaView = t.url != null && isMediaUrl(t.url);
        applyBarVisibility();
        showBar();
        showUrl();
        updateHome();
        applyZoom(t);
        styleUrl();
        urlField.setHint(t.priv ? "Anonymní panel – hledat nebo zadat adresu" : "Hledat nebo zadat adresu");
        updateNav();
    }

    private void attachView(Tab t) {
        GeckoSession s = t.session;
        if (!s.isOpen()) {
            whenOpen(s, () -> {
                if (current == t && t.session == s) attachView(t);
            });
            return;
        }
        if (view.getSession() != s) {
            view.releaseSession();
            view.setSession(s);
        }
        s.setActive(true);
        controller.setTabActive(s, true);
    }

    private void closeTab(Tab t) {
        int i = tabs.indexOf(t);
        if (i < 0) return;
        tabs.remove(i);
        for (Tab o : tabs) if (o.parent == t) o.parent = null;
        if (t == current) {
            if (view.getSession() == t.session) view.releaseSession();
            current = null;
            if (tabs.isEmpty()) {
                switchTo(newTab(HOME));
            } else {
                Tab next = t.parent != null && tabs.contains(t.parent) ? t.parent : tabs.get(Math.max(0, i - 1));
                switchTo(next);
            }
        }
        if (t.session != null) {
            helper.detach(t.session);
            try {
                if (t.session.isOpen()) t.session.stop();
                t.session.close();
            } catch (Exception ignored) {
            }
        }
        updateTabCount();
    }

    private void updateTabCount() {
        int n = tabs.size();
        tabsButton.setText(n > 99 ? ":D" : String.valueOf(n));
        tabsButton.setContentDescription("Panely: " + n);
    }

    /** Náhled aktuálního panelu (zmenšený snímek stránky). */
    private void captureThumb(Tab t) {
        if (t == null || t != current || isHome(t) || view.getSession() != t.session || view.getWidth() == 0) return;
        try {
            view.capturePixels().accept(b -> {
                if (b == null) return;
                int w = Math.max(1, b.getWidth() / 3);
                int h = Math.max(1, Math.min(b.getHeight(), b.getWidth() * 4 / 3) / 3);
                try {
                    Bitmap crop = Bitmap.createBitmap(b, 0, 0, b.getWidth(), Math.min(b.getHeight(), b.getWidth() * 4 / 3));
                    t.thumb = Bitmap.createScaledBitmap(crop, w, h, true);
                } catch (Throwable ignored) {
                }
            }, e -> { });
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
        head.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        TextView closeAll = Ui.text(this, "Zavřít vše", 14, Ui.WARN);
        closeAll.setPadding(dp(10), dp(10), dp(10), dp(10));
        head.addView(closeAll);
        head.addView(Ui.iconButton(this, "✕", v -> {
            tabsOverlay.setVisibility(View.GONE);
            setSecure(current != null && current.priv);
        }));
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
            setSecure(priv[0] || (current != null && current.priv));
            tabN.setBackground(priv[0] ? Ui.round(Ui.TILE, dp(18)) : Ui.edged(BrowserActivity.this, Ui.RAL7021, dp(18)));
            tabA.setBackground(Ui.round(priv[0] ? PRIV : Ui.TILE, dp(18)));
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
                        ? "Žádné anonymní panely. Nic z nich se neukládá – historie, cookies ani data webů; po zavření posledního se všechno smaže."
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
        // náhled aktuálního panelu dorazí za chvíli
        main.postDelayed(() -> {
            if (tabsOverlay.getVisibility() == View.VISIBLE) fill[0].run();
        }, 350);

        TextView add = Ui.text(this, "+  Nový panel", 16, Ui.TEXT);
        add.setGravity(Gravity.CENTER);
        add.setPadding(0, dp(14), 0, dp(14));
        add.setBackground(Ui.edged(BrowserActivity.this, Ui.RAL7021, dp(24)));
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
        GradientDrawable bg = Ui.edged(BrowserActivity.this, Ui.RAL7021, dp(16));
        if (t == current) bg.setStroke(dp(2), t.priv ? PRIV : Ui.TEXT);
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
        shot.setBackground(Ui.round(t.priv ? 0xFF1C1530 : 0xFF25282A, dp(12)));
        shot.setClipToOutline(true);
        if (t.thumb != null && !isHome(t)) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(t.thumb);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            shot.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        } else {
            ImageView iv = new ImageView(this);
            iv.setImageResource(isHome(t) ? R.drawable.ic_add : R.drawable.ic_public);
            iv.setColorFilter(t.priv ? 0xFFB79CFF : Ui.TEXT);
            shot.addView(iv, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        }
        card.addView(shot, new LinearLayout.LayoutParams(-1, dp(190)));
        card.setOnClickListener(v -> {
            switchTo(t);
            tabsOverlay.setVisibility(View.GONE);
        });
        // tah do strany = zavřít panel
        float[] down = new float[2];
        boolean[] swiping = {false};
        card.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = ev.getRawX();
                    down[1] = ev.getRawY();
                    swiping[0] = false;
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - down[0], dy = ev.getRawY() - down[1];
                    if (!swiping[0] && Math.abs(dx) > dp(16) && Math.abs(dx) > 1.5f * Math.abs(dy)) {
                        swiping[0] = true;
                        v.cancelLongPress();
                        v.setPressed(false);
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (!swiping[0]) return false;
                    v.setTranslationX(dx);
                    v.setAlpha(1f - Math.min(0.8f, Math.abs(dx) / v.getWidth()));
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (!swiping[0]) return false;
                    swiping[0] = false;
                    float dx = ev.getRawX() - down[0];
                    if (ev.getActionMasked() == MotionEvent.ACTION_UP && Math.abs(dx) > v.getWidth() * 0.35f) {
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
        // podržení a přetažení na jiný panel = změna pořadí
        card.setOnLongClickListener(v -> {
            v.startDragAndDrop(android.content.ClipData.newPlainText("panel", ""), new View.DragShadowBuilder(v), t, 0);
            v.setAlpha(0.4f);
            return true;
        });
        card.setOnDragListener((v, e) -> {
            Object src = e.getLocalState();
            switch (e.getAction()) {
                case android.view.DragEvent.ACTION_DRAG_STARTED:
                    return src instanceof Tab;
                case android.view.DragEvent.ACTION_DRAG_ENTERED:
                    if (src != t) v.setScaleX(0.94f);
                    if (src != t) v.setScaleY(0.94f);
                    return true;
                case android.view.DragEvent.ACTION_DRAG_EXITED:
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    return true;
                case android.view.DragEvent.ACTION_DROP:
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    if (src instanceof Tab && src != t && tabs.contains(src)) {
                        int to = tabs.indexOf(t);
                        tabs.remove(src);
                        tabs.add(to, (Tab) src);
                        main.post(refresh);
                    }
                    return true;
                case android.view.DragEvent.ACTION_DRAG_ENDED:
                    v.setAlpha(1f);
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    return true;
            }
            return true;
        });
        return card;
    }

    private String tabTitle(Tab t) {
        if (isHome(t)) return "Nový panel";
        return t.title == null || t.title.isEmpty() ? displayUrl(t.url()) : t.title;
    }

    // ------------------------------------------------------------------ adresa a navigace

    private void go(String input) {
        String url = toUrl(input, Prefs.searchUrl(this));
        if (url == null) return;
        hideKeyboard();
        urlField.clearFocus();
        load(current, url);
        view.requestFocus();
    }

    private void load(Tab t, String url) {
        if (isHome(t) && !isHome(url)) t.fromHome = true;
        t.url = url;
        if (t.session == null) {
            ensure(t);
        } else {
            t.session.loadUri(url);
        }
        if (t == current) {
            updateHome();
            showUrl();
        }
    }

    /** Text z adresního řádku → adresa, nebo vyhledávání. */
    static String toUrl(String s, String search) {
        s = s.trim();
        if (s.isEmpty()) return null;
        String lower = s.toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("about:")
                || lower.startsWith("moz-extension://")) return s;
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
        String host = isHome(current) ? null : Uri.parse(current.url()).getHost();
        urlField.setText(isHome(current) ? "" : host != null ? displayUrl(host) : displayUrl(current.url()));
    }

    private static boolean isHome(Tab t) {
        return t == null || isHome(t.url());
    }

    private static boolean isHome(String u) {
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
            row.addView(Ui.line(this, displayUrl(e.url), 12, Ui.TEXT_DIM));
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

    private String barMode = "auto";
    private boolean prefSwipe = true, prefSuggest = true, prefHistory = true;

    private void loadPrefs() {
        barMode = Prefs.barMode(this);
        prefSwipe = Prefs.swipeTabs(this);
        prefSuggest = Prefs.suggest(this);
        prefHistory = Prefs.history(this);
        if ("fixed".equals(barMode)) showBar();
        layoutWeb();
        Gecko.apply(this);
        // vyplňování ze správce hesel (systémová služba automatického vyplňování)
        // GeckoView sama důležitost pro automatické vyplňování nenastavuje – bez toho ji Android
        // do struktury pro správce hesel nemusí zahrnout
        boolean af = Prefs.autofill(this);
        view.setImportantForAutofill(af ? View.IMPORTANT_FOR_AUTOFILL_YES : View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        view.setAutofillEnabled(af);
        if (current != null) applyZoom(current);
    }

    /** Velikost písma podle webu v aktuálním panelu. */
    private void applyZoom(Tab t) {
        if (t != current) return;
        Gecko.zoom(Prefs.zoomFor(this, t.pageHost));
    }

    // ------------------------------------------------------------------ lišta: skrývání a přepínání panelů

    /** Jako Quetta: lišta jede s rolováním plynule, na začátku stránky se vrátí celá. */
    private void onPageScroll(int y, int dy) {
        if ("fixed".equals(barMode)) return;
        if (urlField.hasFocus() || findBar.getVisibility() == View.VISIBLE || swiping || fullScreen) return;
        if (y <= 0) {
            scrollAcc = 0;
            showBar();
            return;
        }
        if (dy == 0) return;
        float h = bottomBar.getHeight();
        if (h <= 0) return;
        bottomBar.animate().cancel();
        float off = Math.max(0, Math.min(h, bottomBar.getTranslationY() + dy));
        bottomBar.setTranslationY(off);
        layoutWeb();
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
        if (h <= 0 || off <= 0 || off >= h) return;
        if (off > h / 2) hideBar();
        else showBar();
    }

    private LinearLayout bottomBar;

    private void hideBar() {
        float h = bottomBar.getHeight();
        if (barHidden && bottomBar.getTranslationY() >= h) return;
        barHidden = true;
        bottomBar.animate().cancel();
        bottomBar.animate().translationY(h).setDuration(160);
    }

    private void showBar() {
        if (findBar.getVisibility() == View.VISIBLE || fullScreen) {
            barHidden = false;
            return;
        }
        toolbar.setVisibility(View.VISIBLE);
        if (!barHidden && bottomBar.getTranslationY() <= 0) return;
        barHidden = false;
        bottomBar.animate().cancel();
        bottomBar.animate().translationY(0).setDuration(160);
    }

    private boolean imeUp, mediaView;

    /**
     * Lišta úplně pryč: celá obrazovka, prohlížení fotky / videa (X), psaní do stránky
     * (klávesnice nahoře, ale ne v adresním řádku ani v hledání).
     */
    private void applyBarVisibility() {
        boolean typing = imeUp && !urlField.hasFocus() && findBar.getVisibility() != View.VISIBLE;
        boolean gone = fullScreen || typing || (mediaView && findBar.getVisibility() != View.VISIBLE && !urlField.hasFocus());
        bottomBar.setVisibility(gone ? View.GONE : View.VISIBLE);
        layoutWeb();
    }

    /**
     * Stránka končí nad lištou (a nad klávesnicí). GeckoView se přeskládá jen v klidu – když lišta
     * stojí celá venku, je stránka nad ní; jakmile zajíždí, stránka sahá až dolů pod ni.
     */
    private void layoutWeb() {
        if (webHolder == null || bottomBar == null) return;
        int bar = bottomBar.getVisibility() == View.VISIBLE && bottomBar.getTranslationY() < 1 ? bottomBar.getHeight() : 0;
        int m = Math.max(imeHeight, bar);
        FrameLayout.LayoutParams wl = (FrameLayout.LayoutParams) webHolder.getLayoutParams();
        if (wl.bottomMargin != m) {
            wl.bottomMargin = m;
            webHolder.setLayoutParams(wl);
        }
    }

    /** Fotka nebo video otevřené přes celou stránku (prohlížeč médií na X). */
    private static boolean isMediaUrl(String url) {
        try {
            Uri u = Uri.parse(url);
            String h = u.getHost();
            if (h == null || !(h.equals("x.com") || h.endsWith(".x.com") || h.equals("twitter.com") || h.endsWith(".twitter.com"))) return false;
            String p = u.getPath();
            return p != null && p.matches(".*/(photo|video)/\\d+/?");
        } catch (Exception e) {
            return false;
        }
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

    /**
     * Menu jako panel zdola: nahoře seznam funkcí (názvy zarovnané k ikonám vpravo, bez rolování),
     * pod ním řádek webu, rozšíření a dlaždice.
     */
    private void showMenu() {
        hideKeyboard();
        android.app.Dialog sheet = new android.app.Dialog(this);
        sheet.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        boolean page = !isHome(current);
        String host = current.pageHost;
        WebExtension ubo = exts.get(Addons.UBO_ID);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(8), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.RAL7015);
        bg.setStroke(Math.max(1, dp(1)), Ui.EDGE);
        bg.setCornerRadii(new float[]{dp(28), dp(28), dp(28), dp(28), 0, 0, 0, 0});
        root.setBackground(bg);
        View handle = new View(this);
        handle.setBackground(Ui.round(0x80FFFFFF, dp(3)));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(40), dp(5));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(12);
        root.addView(handle, hlp);

        // --- karta: rolovací seznam funkcí + řádek webu
        LinearLayout card = sheetCard(root);
        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        // shora dolů (nejpoužívanější dole, blízko palce)
        if (page) sheetRow(items, R.drawable.ic_print, "Uložit jako PDF", sheet, 28);
        if (page) sheetRow(items, R.drawable.ic_download, "Stáhnout video", sheet, 31);
        if (page) sheetRow(items, R.drawable.ic_search, "Najít na stránce", sheet, 5);
        if (page && ubo != null) sheetRow(items, R.drawable.ic_list_alt, "Zablokované požadavky", sheet, 13);
        if (page && Prefs.adblock(this)) sheetRow(items, R.drawable.ic_list_alt, "Blokování na stránce", sheet, 32);
        if (page) sheetRow(items, R.drawable.ic_block, "Schovat prvek", sheet, 29);
        sheetRow(items, R.drawable.ic_shield, "Blokování reklam", sheet, 17);
        sheetRow(items, R.drawable.ic_visibility_off, "Nový anonymní panel", sheet, 22);
        sheetRow(items, R.drawable.ic_history, "Historie", sheet, 4);
        if (page) sheetRow(items, R.drawable.ic_add_to_home_screen, "Přidat na plochu", sheet, 26);
        if (page) sheetRow(items, R.drawable.ic_format_size, "Velikost písma", sheet, 23);
        if (page) sheetRow(items, R.drawable.ic_translate, current.translated ? "Původní stránka" : "Přeložit stránku", sheet, 30);
        items.setPadding(0, dp(6), 0, dp(6));
        card.addView(items, new LinearLayout.LayoutParams(-1, -2));

        if (page) {
            sheetDivider(card);
            LinearLayout head = new LinearLayout(this);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(dp(20), dp(6), dp(8), dp(6));
            String title = current.title;
            TextView name = Ui.line(this, (host != null ? displayUrl(host) : (title == null ? "" : title)) + "  ›", 17, Ui.TEXT_DIM);
            name.setPadding(0, dp(10), 0, dp(10));
            if (host != null) name.setOnClickListener(v -> {
                // nastavení tohohle webu na jednom místě
                sheet.dismiss();
                siteSettings(current, host);
            });
            head.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            if (ubo != null) {
                // uBO: ikona a počet zablokovaných na stránce; klepnutí = jeho okno (vypnutí pro web apod.)
                View shield = extensionButton(ubo, sheet, true);
                if (shield != null) head.addView(shield, new LinearLayout.LayoutParams(dp(48), dp(44)));
            }
            boolean fav = Bookmarks.get(this).byUrl(current.url()) != null;
            ImageView star = icon(fav ? R.drawable.ic_star_fill : R.drawable.ic_star, Ui.TEXT);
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
            card.addView(head);
        }

        // --- tlačítka rozšíření (kromě uBO, ten je u webu)
        LinearLayout extRow = new LinearLayout(this);
        extRow.setGravity(Gravity.CENTER_VERTICAL);
        extRow.setPadding(dp(14), dp(4), dp(14), dp(4));
        for (WebExtension e : exts.values()) {
            if (page && Addons.UBO_ID.equals(e.id)) continue;
            View b = extensionButton(e, sheet, false);
            if (b != null) extRow.addView(b, new LinearLayout.LayoutParams(dp(52), dp(48)));
        }
        if (extRow.getChildCount() > 0) {
            LinearLayout c2 = sheetCard(root);
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.addView(extRow);
            c2.addView(hs);
        }

        // --- navigace, která se do lišty nevešla: vpřed, obnovit, oblíbené, nový panel, zavřít panel
        LinearLayout navCard = sheetCard(root);
        LinearLayout navRow = new LinearLayout(this);
        navRow.setPadding(dp(4), dp(2), dp(4), dp(2));
        ImageView fwd = icon(R.drawable.ic_arrow_forward, Ui.TEXT);
        fwd.setAlpha(current.canForward ? 1f : 0.3f);
        fwd.setOnClickListener(v -> {
            sheet.dismiss();
            if (current.session != null && current.canForward) current.session.goForward();
        });
        navRow.addView(fwd, new LinearLayout.LayoutParams(0, dp(52), 1f));
        ImageView rl = icon(R.drawable.ic_refresh, Ui.TEXT);
        rl.setAlpha(page ? 1f : 0.3f);
        rl.setOnClickListener(v -> {
            sheet.dismiss();
            if (!isHome(current) && current.session != null) current.session.reload();
        });
        navRow.addView(rl, new LinearLayout.LayoutParams(0, dp(52), 1f));
        boolean starred = page && Bookmarks.get(this).byUrl(current.url()) != null;
        ImageView st = icon(starred ? R.drawable.ic_star_fill : R.drawable.ic_star, Ui.TEXT);
        st.setAlpha(page ? 1f : 0.3f);
        st.setOnClickListener(v -> {
            sheet.dismiss();
            bookmarkDialog();
        });
        navRow.addView(st, new LinearLayout.LayoutParams(0, dp(52), 1f));
        ImageView nt = icon(R.drawable.ic_note_add, Ui.TEXT);
        nt.setOnClickListener(v -> {
            sheet.dismiss();
            switchTo(newTab(HOME, current != null && current.priv));
            focusUrl();
        });
        nt.setOnLongClickListener(v -> {
            // podržení: rovnou anonymní panel
            sheet.dismiss();
            switchTo(newTab(HOME, true));
            focusUrl();
            return true;
        });
        navRow.addView(nt, new LinearLayout.LayoutParams(0, dp(52), 1f));
        ImageView cl = icon(R.drawable.ic_close, Ui.TEXT);
        cl.setOnClickListener(v -> {
            sheet.dismiss();
            closeTab(current);
            if (isHome(current)) focusUrl();
        });
        navRow.addView(cl, new LinearLayout.LayoutParams(0, dp(52), 1f));
        navCard.addView(navRow);

        // --- dlaždice (blízko palce)
        LinearLayout c1 = sheetCard(root);
        LinearLayout tiles = new LinearLayout(this);
        tiles.setPadding(dp(10), dp(10), dp(10), dp(10));
        sheetTile(tiles, R.drawable.ic_star, "Oblíbené", sheet, 20);
        sheetTile(tiles, R.drawable.ic_download, "Stahování", sheet, 15);
        sheetTile(tiles, R.drawable.ic_extension, "Rozšíření", sheet, 16);
        sheetTile(tiles, R.drawable.ic_settings, "Nastavení", sheet, 11);
        c1.addView(tiles);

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

    /** Tlačítko rozšíření s ikonou a odznakem (počet). Klepnutí = jeho okno, podržení = správa. */
    private View extensionButton(WebExtension ext, android.app.Dialog sheet, boolean compact) {
        WebExtension.Action a = actionFor(ext.id);
        if (a == null) return null;
        FrameLayout b = new FrameLayout(this);
        b.setPadding(dp(8), dp(6), dp(8), dp(6));
        b.setClickable(true);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImageResource(R.drawable.ic_extension);
        iv.setColorFilter(Ui.TEXT);
        b.addView(iv, new FrameLayout.LayoutParams(dp(compact ? 24 : 28), dp(compact ? 24 : 28), Gravity.CENTER));
        if (a.icon != null) {
            a.icon.getBitmap(dp(48)).accept(bmp -> {
                if (bmp != null) {
                    iv.clearColorFilter();
                    iv.setImageBitmap(bmp);
                }
            }, e -> { });
        }
        String badge = a.badgeText;
        if (badge != null && !badge.isEmpty()) {
            TextView t = Ui.text(this, badge, 9, Ui.TEXT);
            t.setPadding(dp(4), 0, dp(4), 0);
            t.setBackground(Ui.round(0xFF5A5D66, dp(8)));
            b.addView(t, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END));
        }
        if (Boolean.FALSE.equals(a.enabled)) b.setAlpha(0.4f);
        b.setContentDescription(Addons.name(ext));
        b.setOnClickListener(v -> {
            sheet.dismiss();
            clickExtension(ext.id);
        });
        b.setOnLongClickListener(v -> {
            sheet.dismiss();
            startActivity(new Intent(this, ExtensionsActivity.class));
            return true;
        });
        return b;
    }

    private LinearLayout sheetCard(LinearLayout root) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.edged(BrowserActivity.this, Ui.RAL7021, dp(24)));
        c.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        root.addView(c, lp);
        return c;
    }

    private void sheetDivider(LinearLayout parent) {
        View d = new View(this);
        d.setBackgroundColor(Ui.EDGE);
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
        t.setBackground(Ui.edged(BrowserActivity.this, Ui.TILE, dp(20)));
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
            sheet.dismiss();
            onMenu(action);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.leftMargin = dp(4);
        lp.rightMargin = dp(4);
        row.addView(t, lp);
    }

    private TextView sheetRow(LinearLayout parent, int icon, String label, android.app.Dialog sheet, int action) {
        // název zarovnaný doprava k ikoně, ikony v jednom sloupci
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        r.setPadding(dp(20), 0, dp(22), 0);
        r.setClickable(true);
        TextView tv = Ui.line(this, label, 15, Ui.TEXT);
        tv.setGravity(Gravity.END);
        tv.setPadding(0, 0, dp(16), 0);
        r.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.TEXT);
        r.addView(iv, new LinearLayout.LayoutParams(dp(26), dp(26)));
        r.setOnClickListener(v -> {
            sheet.dismiss();
            onMenu(action);
        });
        parent.addView(r, new LinearLayout.LayoutParams(-1, dp(46)));
        return tv;
    }

    private boolean onMenu(int action) {
        String url = current.url();
        GeckoSession s = current.session;
        switch (action) {
            case 4:
                startActivityForResult(new Intent(this, HistoryActivity.class), REQ_HISTORY);
                return true;
            case 5:
                openFind();
                return true;
            case 7:
                if (isHome(current)) return true;
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_TEXT, url);
                startActivity(Intent.createChooser(send, null));
                return true;
            case 11:
                startActivity(new Intent(this, SettingsActivity.class));
                return true;
            case 13: {
                // záznamník požadavků uBO
                WebExtension ubo = exts.get(Addons.UBO_ID);
                if (ubo != null && ubo.metaData.baseUrl != null) {
                    switchTo(newTab(ubo.metaData.baseUrl + "logger-ui.html"));
                }
                return true;
            }
            case 15:
                startActivityForResult(new Intent(this, DownloadsActivity.class), REQ_DOWNLOADS);
                return true;
            case 16:
                startActivity(new Intent(this, ExtensionsActivity.class));
                return true;
            case 17: {
                // nastavení uBO (seznamy filtrů, vlastní pravidla, výjimky)
                WebExtension ubo = exts.get(Addons.UBO_ID);
                if (ubo != null && ubo.metaData.optionsPageUrl != null && !Prefs.adblock(this)) {
                    switchTo(newTab(ubo.metaData.optionsPageUrl));
                } else {
                    // vestavěné blokování (seznamy filtrů, weby)
                    startActivity(new Intent(this, SettingsActivity.class).putExtra("section", "BLOCK"));
                }
                return true;
            }
            case 32:
                showAdDiag(current);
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
                    String t = current.title;
                    bm.add(bm.quickAccess(), t == null || t.isEmpty() ? displayUrl(url) : t, url);
                    Toast.makeText(this, "Přidáno do Rychlého přístupu", Toast.LENGTH_SHORT).show();
                }
                updateNav();
                return true;
            }
            case 22:
                switchTo(newTab(HOME, true));
                focusUrl();
                return true;
            case 23:
                askZoom();
                return true;
            case 29:
                pickElement();
                return true;
            case 30:
                translate(current);
                return true;
            case 31:
                downloadPageVideo(current);
                return true;
            case 26:
                addToHome(current);
                return true;
            case 28:
                print(current);
                return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ úvodní stránka

    private ScrollView homeView;

    /** Nový panel: místo prázdné stránky oblíbené (Rychlý přístup). */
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
        TextView lt = Ui.text(this, "PNet", 26, Ui.TEXT);
        lt.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        lt.setPadding(dp(12), 0, 0, 0);
        logo.addView(lt);
        col.addView(logo);

        Bookmarks bm = Bookmarks.get(this);
        List<Bookmarks.Item> favs = bm.top(40);
        homeSection(col, Bookmarks.QUICK, v -> onMenu(20));
        LinearLayout grid = homeGrid(col);
        for (Bookmarks.Item f : favs) {
            homeTile(grid, f.title, f.url, f.id, () -> new android.app.AlertDialog.Builder(this)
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
        row.addView(Ui.text(this, title, 15, Ui.TEXT), new LinearLayout.LayoutParams(0, -2, 1f));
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

    /** Dlaždice; {@code bookmarkId} ≥ 0 = Rychlý přístup (podržením a přetažením jde přesunout). */
    private void homeTile(LinearLayout grid, String label, String url, long bookmarkId, Runnable longPress) {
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
        circle.setBackground(Ui.edged(BrowserActivity.this, Ui.RAL7021, dp(14)));
        String host = Uri.parse(url).getHost();
        Bitmap ic = Bookmarks.get(this).icon(host);
        if (ic != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(ic);
            circle.addView(iv, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        } else {
            String base = host == null ? "?" : (host.startsWith("www.") ? host.substring(4) : host);
            TextView letter = Ui.text(this, base.isEmpty() ? "?" : base.substring(0, 1).toUpperCase(), 17, Ui.TEXT);
            letter.setGravity(Gravity.CENTER);
            circle.addView(letter, new FrameLayout.LayoutParams(-1, -1));
            // ikona ještě není uložená – stáhne se jednou a písmeno se nahradí
            Bookmarks.get(this).fetchIcon(host, bmp -> {
                circle.removeAllViews();
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(bmp);
                circle.addView(iv, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
            });
        }
        t.addView(circle, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView tv = Ui.line(this, label, 11, Ui.TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(6), 0, 0);
        t.addView(tv, new LinearLayout.LayoutParams(-1, -2));
        t.setOnClickListener(v -> {
            hideKeyboard();
            urlField.clearFocus();
            load(current, url);
        });
        if (bookmarkId < 0) {
            t.setOnLongClickListener(v -> {
                longPress.run();
                return true;
            });
        } else {
            // podržení: přetáhnout na jinou dlaždici = přesun; pustit na místě = nabídka
            t.setOnLongClickListener(v -> {
                v.startDragAndDrop(android.content.ClipData.newPlainText("dlaždice", ""), new View.DragShadowBuilder(v), bookmarkId, 0);
                v.setAlpha(0.4f);
                return true;
            });
            t.setOnDragListener((v, e) -> {
                Object src = e.getLocalState();
                switch (e.getAction()) {
                    case android.view.DragEvent.ACTION_DRAG_STARTED:
                        return src instanceof Long;
                    case android.view.DragEvent.ACTION_DRAG_ENTERED:
                        v.setBackground(Ui.round(Ui.RAL7021, dp(14)));
                        return true;
                    case android.view.DragEvent.ACTION_DRAG_EXITED:
                        v.setBackground(null);
                        return true;
                    case android.view.DragEvent.ACTION_DROP:
                        v.setBackground(null);
                        if (src instanceof Long && (Long) src != bookmarkId) {
                            Bookmarks.get(this).moveTo((Long) src, bookmarkId);
                            main.post(this::updateHome);
                        } else {
                            main.post(longPress);
                        }
                        return true;
                    case android.view.DragEvent.ACTION_DRAG_ENDED:
                        v.setAlpha(1f);
                        v.setBackground(null);
                        return true;
                }
                return true;
            });
        }
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
    }

    /** Doplní poslední řádek mřížky prázdnými místy, ať dlaždice nejsou roztažené. */
    private void homeGridFinish(LinearLayout grid) {
        if (grid.getChildCount() == 0) return;
        LinearLayout row = (LinearLayout) grid.getChildAt(grid.getChildCount() - 1);
        while (row.getChildCount() < 4) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
    }

    // ------------------------------------------------------------------ tisk

    /** Tisk přes systém (i uložení jako PDF) – Gecko vyrobí PDF stránky. */
    private void print(Tab t) {
        if (t == null || t.session == null) return;
        String title = t.title == null || t.title.isEmpty() ? "PNet" : t.title;
        t.session.saveAsPdf().accept(pdf -> {
            if (pdf == null) return;
            android.print.PrintManager pm = (android.print.PrintManager) getSystemService(PRINT_SERVICE);
            pm.print(title, new GeckoViewPrintDocumentAdapter(pdf, this), null);
        }, e -> Toast.makeText(this, "Tisk se nepovedl", Toast.LENGTH_SHORT).show());
    }

    // ------------------------------------------------------------------ podržení prstu

    /**
     * Blokování na stránce (jako diagnostika v PNet Lite): co se na panelu zablokovalo a kterým pravidlem;
     * klepnutím doménu na tomhle webu povolíš. Vše jen v telefonu.
     */
    private void showAdDiag(Tab t) {
        if (t == null || t.session == null) return;
        String host = t.pageHost;
        JSONObject msg = new JSONObject();
        try {
            msg.put("cmd", "blocked");
        } catch (Exception ignored) {
        }
        helper.request(t.session, msg, r -> {
            if (isFinishing()) return;
            String err = Helper.errorOf(r);
            if (err != null) {
                Toast.makeText(this, "Blokování: " + err, Toast.LENGTH_SHORT).show();
                return;
            }
            JSONArray list = r instanceof JSONArray ? (JSONArray) r : new JSONArray();
            AdFilters af = AdFilters.get(this);
            android.app.AlertDialog[] dlg = {null};
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(20), dp(8), dp(20), dp(8));
            TextView info = Ui.text(this, "Zablokované požadavky na panelu (nejnovější nahoře) – klepnutím doménu na "
                    + "tomhle webu povolíš.", 13, Ui.TEXT_DIM);
            info.setPadding(0, 0, 0, dp(8));
            box.addView(info);
            if (host != null) {
                for (String dom : AdFilters.allowed(this, host)) {
                    TextView a = Ui.text(this, "✓ povoleno: " + dom + "  (klepni = zase blokovat)", 14, Ui.TEXT);
                    a.setPadding(0, dp(8), 0, dp(8));
                    a.setOnClickListener(v -> {
                        af.setAllowed(host, dom, false);
                        if (dlg[0] != null) dlg[0].dismiss();
                        t.session.reload();
                        Toast.makeText(this, dom + " se na " + host + " zase blokuje", Toast.LENGTH_SHORT).show();
                    });
                    box.addView(a);
                }
            }
            StringBuilder dump = new StringBuilder();
            int shown = 0;
            for (int i = list.length() - 1; i >= 0; i--) {
                JSONArray e = list.optJSONArray(i);
                if (e == null) continue;
                String u = e.optString(0), why = e.optString(1);
                dump.append(u).append("\n   ").append(why).append('\n');
                if (shown++ >= 150) continue;
                Uri uu = Uri.parse(u);
                String rh = uu.getHost();
                String path = uu.getPath();
                if (path != null && path.length() > 50) path = path.substring(0, 50) + "…";
                TextView row = Ui.text(this, rh + (path == null ? "" : path) + "\n   " + why, 12, Ui.TEXT);
                row.setTypeface(android.graphics.Typeface.MONOSPACE);
                row.setPadding(0, dp(6), 0, dp(6));
                if (host != null && rh != null) row.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                        .setTitle("Povolit " + rh + "?")
                        .setMessage("Na " + host + " se požadavky na " + rh + " přestanou blokovat. Zrušit jde tady v Blokování na stránce.")
                        .setPositiveButton("Povolit", (x, w) -> {
                            af.setAllowed(host, rh, true);
                            if (dlg[0] != null) dlg[0].dismiss();
                            t.session.reload();
                        })
                        .setNegativeButton("Zrušit", null)
                        .show());
                box.addView(row);
            }
            if (list.length() == 0) box.addView(Ui.text(this, "Na tomhle panelu se zatím nic nezablokovalo.", 14, Ui.TEXT));
            ScrollView sv = new ScrollView(this);
            sv.addView(box);
            String page = t.url;
            android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                    .setTitle("Zablokováno: " + list.length())
                    .setView(sv)
                    .setNegativeButton("Zavřít", null)
                    .setNeutralButton("Kopírovat", (x, w) -> copy(page + "\n\nZABLOKOVÁNO:\n" + dump));
            if (host != null) {
                boolean off = AdFilters.noBlock(this, host);
                b.setPositiveButton(off ? "Zapnout na webu" : "Vypnout na webu", (x, w) -> {
                    af.setNoBlock(host, !off);
                    t.session.reload();
                });
            }
            dlg[0] = b.show();
        });
    }

    /** Kontextová nabídka při podržení: odkaz, obrázek, video. Video pod prstem najde vestavěný pomocník. */
    private void contextMenu(Tab t, GeckoSession.ContentDelegate.ContextElement el) {
        boolean media = el.type == GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO
                || el.type == GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO;
        JSONObject msg = new JSONObject();
        try {
            msg.put("cmd", "videos");
            msg.put("marked", true);
            msg.put("all", media);
        } catch (Exception ignored) {
        }
        boolean[] shown = {false};
        Helper.Result show = r -> {
            if (shown[0] || isFinishing()) return;
            shown[0] = true;
            showContextMenu(t, el, r instanceof JSONObject && Helper.errorOf(r) == null ? (JSONObject) r : null);
        };
        helper.request(t.session, msg, show);
        // kdyby stránka neodpověděla hned, nabídka bez videa
        main.postDelayed(() -> show.done(null), 700);
    }

    private void showContextMenu(Tab t, GeckoSession.ContentDelegate.ContextElement el, JSONObject vids) {
        List<String> labels = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        String link = el.linkUri;
        String src = el.srcUri;
        boolean isVideo = el.type == GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO;
        boolean isAudio = el.type == GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO;
        JSONArray items = vids != null ? vids.optJSONArray("items") : null;
        boolean found = vids != null && vids.optBoolean("found");
        boolean audio = isAudio || vids != null && vids.optBoolean("audio");
        // video nahoře – kvůli němu se podržení dělá nejčastěji
        if (items != null && items.length() > 0) {
            labels.add(audio ? "Stáhnout zvuk" : "Stáhnout video");
            acts.add(() -> downloadMedia(t, items, vids.optString("title")));
        } else if (isVideo || isAudio || found) {
            labels.add(audio ? "Stáhnout zvuk" : "Stáhnout video");
            acts.add(() -> {
                if (src != null && (src.startsWith("http://") || src.startsWith("https://"))) {
                    Downloader.url(this, src, t.url);
                } else {
                    // MSE / blob: web posílá video po kouscích, celý soubor neexistuje
                    Toast.makeText(this, "Tohle video web posílá po kouscích (stream) – celé stáhnout nejde", Toast.LENGTH_LONG).show();
                }
            });
        }
        if (isVideo || found && !audio) {
            labels.add("Obraz v obraze");
            acts.add(() -> startPip(true));
        }
        if (link != null && !link.startsWith("javascript:")) {
            labels.add("Otevřít v novém panelu");
            acts.add(() -> {
                Tab n = newTab(link, t.priv);
                n.parent = t;
                n.desktop = t.desktop;
                switchTo(n);
            });
            if (!t.priv) {
                labels.add("Otevřít v anonymním panelu");
                acts.add(() -> switchTo(newTab(link, true)));
            }
            labels.add("Kopírovat odkaz");
            acts.add(() -> copy(link));
            labels.add("Sdílet odkaz");
            acts.add(() -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, link), null)));
            labels.add("Stáhnout odkaz");
            acts.add(() -> Downloader.url(this, link, t.url));
        }
        if (el.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE && src != null) {
            labels.add("Otevřít obrázek v novém panelu");
            acts.add(() -> switchTo(newTab(src, t.priv)));
            labels.add("Stáhnout obrázek");
            acts.add(() -> Downloader.url(this, src, t.url));
            labels.add("Kopírovat adresu obrázku");
            acts.add(() -> copy(src));
        }
        if ((isVideo || isAudio) && src != null && (src.startsWith("http://") || src.startsWith("https://"))) {
            labels.add("Kopírovat adresu videa");
            acts.add(() -> copy(src));
        }
        if (labels.isEmpty()) return;
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                .setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run());
        String head = link != null ? link : src;
        if (head != null && !head.startsWith("blob:")) b.setTitle(displayUrl(head));
        b.show();
    }

    /** Stažení videa / zvuku ze seznamu od pomocníka; víc souborů (kvality) = výběr. */
    private void downloadMedia(Tab t, JSONArray items, String pageTitle) {
        if (items.length() == 1) {
            Downloader.url(this, items.optJSONObject(0).optString("url"), t.url);
            return;
        }
        String[] names = new String[items.length()];
        for (int i = 0; i < names.length; i++) {
            JSONObject o = items.optJSONObject(i);
            String u = o.optString("url");
            String file = Uri.parse(u).getLastPathSegment();
            String label = o.optString("label");
            names[i] = (label.isEmpty() ? "" : label + "  ·  ") + (file == null ? displayUrl(u) : file);
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(pageTitle == null || pageTitle.isEmpty() ? "Které stáhnout?" : pageTitle)
                .setItems(names, (d, w) -> Downloader.url(this, items.optJSONObject(w).optString("url"), t.url))
                .show();
    }

    /** Menu → Stáhnout video: všechna videa na stránce. */
    private void downloadPageVideo(Tab t) {
        if (t == null || t.session == null) return;
        JSONObject msg = new JSONObject();
        try {
            msg.put("cmd", "videos");
            msg.put("marked", false);
            msg.put("all", true);
        } catch (Exception ignored) {
        }
        helper.request(t.session, msg, r -> {
            String err = Helper.errorOf(r);
            JSONObject o = r instanceof JSONObject ? (JSONObject) r : null;
            JSONArray items = o != null ? o.optJSONArray("items") : null;
            if (err != null) {
                Toast.makeText(this, "Stáhnout video: " + err, Toast.LENGTH_SHORT).show();
            } else if (items != null && items.length() > 0) {
                downloadMedia(t, items, o.optString("title"));
            } else if (o != null && o.optBoolean("found")) {
                Toast.makeText(this, "Video web posílá po kouscích (stream) – celé stáhnout nejde", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "Na stránce není video", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void copy(String text) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("odkaz", text));
        Toast.makeText(this, "Zkopírováno", Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ překlad stránky

    private boolean translating;

    /** Přeloží stránku do jazyka telefonu v telefonu (Firefox Translations), nebo vrátí originál. */
    private void translate(Tab t) {
        if (t == null || t.session == null) return;
        org.mozilla.geckoview.TranslationsController.SessionTranslation st = t.session.getSessionTranslation();
        if (st == null) {
            Toast.makeText(this, "Překlad tady není k dispozici", Toast.LENGTH_SHORT).show();
            return;
        }
        if (t.translated) {
            st.restoreOriginalPage().accept(v -> t.translated = false,
                    e -> Toast.makeText(this, "Původní stránka se nevrátila", Toast.LENGTH_SHORT).show());
            return;
        }
        String to = java.util.Locale.getDefault().getLanguage();
        String from = t.docLang;
        if (from == null || from.isEmpty()) {
            Toast.makeText(this, "Jazyk stránky se ještě nepoznal – zkus to, až se načte", Toast.LENGTH_SHORT).show();
            return;
        }
        if (from.equalsIgnoreCase(to)) {
            Toast.makeText(this, "Stránka už je v jazyce telefonu", Toast.LENGTH_SHORT).show();
            return;
        }
        translating = true;
        Toast.makeText(this, "Překládám… (poprvé se stáhne jazykový model)", Toast.LENGTH_SHORT).show();
        st.translate(from, to, new org.mozilla.geckoview.TranslationsController.SessionTranslation.TranslationOptions.Builder()
                .downloadModel(true).build())
                .accept(v -> { }, e -> {
                    translating = false;
                    Toast.makeText(this, "Překlad se nepovedl: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
    }

    // ------------------------------------------------------------------ schovávání prvků

    /** Výběr prvku na stránce: klepnutím označit, Větší/Menší upravit, Schovat – pravidlo se pamatuje pro web. */
    private void pickElement() {
        JSONObject msg = new JSONObject();
        try {
            msg.put("cmd", "pick");
        } catch (Exception ignored) {
        }
        helper.request(current != null ? current.session : null, msg, r -> {
            String err = Helper.errorOf(r);
            if (err != null) Toast.makeText(this, "Schovat prvek: " + err, Toast.LENGTH_LONG).show();
        });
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
        findField.requestFocus();
        findField.post(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.showSoftInput(findField, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    /** text == null → další/předchozí výskyt. */
    private void find(String text, int flags) {
        if (current == null || current.session == null) return;
        if (text != null && text.isEmpty()) {
            current.session.getFinder().clear();
            findCount.setText("");
            return;
        }
        current.session.getFinder().setDisplayFlags(GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL);
        current.session.getFinder().find(text, flags).accept(r -> {
            if (r == null) return;
            findCount.setText(r.total == 0 ? "0/0" : r.current + "/" + r.total);
        }, e -> { });
    }

    private void closeFind() {
        if (findBar.getVisibility() != View.VISIBLE) return;
        if (current != null && current.session != null) current.session.getFinder().clear();
        findBar.setVisibility(View.GONE);
        barHidden = true;
        showBar();
        hideKeyboard();
    }

    // ------------------------------------------------------------------ Zpět

    private void handleBack() {
        if (popup != null) {
            popup.dismiss();
        } else if (fullScreen && current != null && current.session != null) {
            current.session.exitFullScreen();
        } else if (tabsOverlay.getVisibility() == View.VISIBLE) {
            tabsOverlay.setVisibility(View.GONE);
        } else if (findBar.getVisibility() == View.VISIBLE) {
            closeFind();
        } else if (urlField.hasFocus()) {
            hideKeyboard();
            urlField.clearFocus();
            view.requestFocus();
        } else if (!isHome(current) && current.canBack && current.session != null) {
            current.session.goBack();
        } else if (!isHome(current) && current.fromHome) {
            // web otevřený z úvodní stránky: zpátky na ni
            goHome(current);
        } else if (current.external) {
            // otevřeno z jiné aplikace: zavřít a vrátit se do ní
            closeTab(current);
            moveTaskToBack(true);
        } else if (isHome(current) && tabs.size() == 1) {
            // poslední panel s úvodní stránkou: aplikaci schovat
            moveTaskToBack(true);
        } else {
            // začátek historie (i chybová / offline stránka): panel zavřít
            closeTab(current);
        }
    }

    /** Panel přejde na úvodní stránku (Rychlý přístup). */
    private void goHome(Tab t) {
        t.fromHome = false;
        t.homeExpected = true;
        t.url = HOME;
        t.pageHost = null;
        if (t.session != null) t.session.loadUri(HOME);
        if (t == current) {
            progress.setVisibility(View.GONE);
            updateHome();
            showUrl();
            updateNav();
        }
    }

    /** Zástupce webu na ploše – otevře web přímo v PNetu (Zpět pak vrací do spouštěče). */
    private void addToHome(Tab t) {
        android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) {
            Toast.makeText(this, "Spouštěč neumí přidat zástupce", Toast.LENGTH_SHORT).show();
            return;
        }
        String url = t.url();
        String host = Uri.parse(url).getHost();
        String title = t.title;
        if (title == null || title.isEmpty()) title = displayUrl(url);
        int size = 288;
        Bitmap icon = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(icon);
        c.drawColor(Ui.RAL7021);
        Bitmap fav = Bookmarks.get(this).icon(host);
        if (fav != null) {
            int s = 120;
            c.drawBitmap(fav, null, new android.graphics.Rect((size - s) / 2, (size - s) / 2, (size + s) / 2, (size + s) / 2),
                    new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        } else {
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setColor(Ui.TEXT);
            p.setTextSize(110);
            p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            String base = host == null ? "?" : (host.startsWith("www.") ? host.substring(4) : host);
            c.drawText(base.substring(0, 1).toUpperCase(), size / 2f, size / 2f + 38, p);
        }
        Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setClass(this, BrowserActivity.class);
        android.content.pm.ShortcutInfo info = new android.content.pm.ShortcutInfo.Builder(this, "web-" + url.hashCode())
                .setShortLabel(title.length() > 24 ? title.substring(0, 24) : title)
                .setLongLabel(title)
                .setIcon(android.graphics.drawable.Icon.createWithAdaptiveBitmap(icon))
                .setIntent(open)
                .build();
        sm.requestPinShortcut(info, null);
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
        if (ACTION_OPEN.equals(intent.getAction())) {
            // z obrazovky Rozšíření (nastavení rozšíření)
            String url = intent.getStringExtra(EXTRA_URL);
            setIntent(new Intent());
            if (url == null) return false;
            switchTo(newTab(url));
            tabsOverlay.setVisibility(View.GONE);
            return true;
        }
        if (!Intent.ACTION_VIEW.equals(intent.getAction()) || intent.getData() == null) return false;
        String scheme = intent.getData().getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme)) return false;
        String url = intent.getDataString();
        setIntent(new Intent());
        Tab t = newTab(url);
        t.external = true;
        switchTo(t);
        tabsOverlay.setVisibility(View.GONE);
        return true;
    }

    // ------------------------------------------------------------------ delegáti Gecka (pro každý panel)

    private final class Nav implements GeckoSession.NavigationDelegate {
        private final Tab tab;

        Nav(Tab tab) {
            this.tab = tab;
        }

        // novější GeckoView má navíc hasUserGesture; obě podoby bez @Override, ať to sedí na každou verzi
        public void onLocationChange(GeckoSession session, String url, List<ContentPermission> perms, Boolean hasUserGesture) {
            locationChanged(tab, url);
        }

        public void onLocationChange(GeckoSession session, String url, List<ContentPermission> perms) {
            locationChanged(tab, url);
        }

        @Override
        public void onCanGoBack(GeckoSession session, boolean can) {
            tab.canBack = can;
        }

        @Override
        public void onCanGoForward(GeckoSession session, boolean can) {
            tab.canForward = can;
            if (tab == current) updateNav();
        }

        @Override
        public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession session, LoadRequest req) {
            return GeckoResult.fromValue(handleLoad(tab, req.uri, req.isRedirect, true));
        }

        @Override
        public GeckoResult<AllowOrDeny> onSubframeLoadRequest(GeckoSession session, LoadRequest req) {
            return GeckoResult.fromValue(handleLoad(tab, req.uri, req.isRedirect, false));
        }

        /** target=_blank a window.open: nový panel navrch, Zpět ho zavře. */
        @Override
        public GeckoResult<GeckoSession> onNewSession(GeckoSession session, String uri) {
            Tab t = newTab(uri, tab.priv);
            t.parent = tab;
            t.desktop = tab.desktop;
            GeckoSession s = makeSession(t);
            whenOpen(s, () -> attachExtensions(s));
            switchTo(t);
            return GeckoResult.fromValue(s);
        }

        @Override
        public GeckoResult<String> onLoadError(GeckoSession session, String uri, WebRequestError error) {
            Uri u = uri == null ? null : Uri.parse(uri);
            if (u != null && "https".equals(u.getScheme()) && u.getHost() != null && u.getHost().equals(tab.upgradedHost)) {
                tab.upgradedHost = null;
                askHttp(tab, u);
            }
            return GeckoResult.fromValue(errorPage(uri, error));
        }
    }

    private void locationChanged(Tab tab, String url) {
        if (url == null) return;
        // úvodní about:blank nové session nepřepíše adresu, která se teprve načítá
        if (HOME.equals(url) && !tab.started && !isHome(tab)) return;
        // Gecko při přepnutí procesu (hlavně Zpět na jiný web) nahlásí na okamžik about:blank –
        // bez tohohle by problikla úvodní stránka; skutečný návrat na ni hlásí historie / goHome
        if (HOME.equals(url) && !isHome(tab) && !tab.homeExpected) return;
        if (HOME.equals(url)) tab.homeExpected = false;
        tab.url = url;
        if (tab == current) {
            boolean media = isMediaUrl(url);
            if (media != mediaView) {
                mediaView = media;
                applyBarVisibility();
            }
        }
        String host = Uri.parse(url).getHost();
        if (host != null && !host.equals(tab.pageHost)) {
            tab.pageHost = host;
            applyZoom(tab);
        }
        if (tab == current) {
            showUrl();
            updateHome();
            updateNav();
        }
    }

    /** Rozhodne o načtení adresy: https místo http, jiné aplikace (mailto:, tel:, intent: …). */
    private AllowOrDeny handleLoad(Tab tab, String url, boolean redirect, boolean topLevel) {
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        switch (scheme) {
            case "http":
                if (topLevel && httpsUpgrade(tab, uri, redirect)) return AllowOrDeny.DENY;
                return AllowOrDeny.ALLOW;
            case "https":
            case "about":
            case "data":
            case "blob":
            case "javascript":
            case "moz-extension":
            case "resource":
            case "view-source":
            case "file":
                return AllowOrDeny.ALLOW;
            case "intent":
                openIntentUri(tab, url);
                return AllowOrDeny.DENY;
            default:
                // mailto:, tel:, market:, aplikační odkazy …
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(this, "Žádná aplikace neumí otevřít " + scheme + ":", Toast.LENGTH_SHORT).show();
                }
                return AllowOrDeny.DENY;
        }
    }

    private void openIntentUri(Tab tab, String s) {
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
                    load(tab, fallback);
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** Jednoduchá chybová stránka (Gecko ji sám nemá). */
    private String errorPage(String uri, WebRequestError error) {
        String title, text;
        switch (error.code) {
            case WebRequestError.ERROR_UNKNOWN_HOST:
                title = "Web nejde najít";
                text = "Adresa neexistuje, nebo telefon není připojený k internetu.";
                break;
            case WebRequestError.ERROR_CONNECTION_REFUSED:
                title = "Web odmítl spojení";
                text = "Server teď nepřijímá spojení.";
                break;
            case WebRequestError.ERROR_NET_TIMEOUT:
                title = "Web neodpovídá";
                text = "Spojení vypršelo. Zkus to za chvíli znovu.";
                break;
            case WebRequestError.ERROR_OFFLINE:
                title = "Bez připojení";
                text = "Telefon není připojený k internetu.";
                break;
            case WebRequestError.ERROR_SECURITY_BAD_CERT:
            case WebRequestError.ERROR_SECURITY_SSL:
                title = "Zabezpečené spojení selhalo";
                text = "Certifikát webu není platný nebo spojení nejde ověřit. Někdo by mohl odposlouchávat.";
                break;
            default:
                title = "Stránka se nenačetla";
                text = "Chyba " + error.code + ".";
        }
        String html = "<!DOCTYPE html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>" + esc(title) + "</title><style>body{margin:0;padding:48px 24px;background:#000;color:#fff;font-family:sans-serif}"
                + "h1{font-size:24px;font-weight:500}p{color:#8E9099;line-height:1.5}code{color:#7DB0FF;word-break:break-all}"
                + "a{display:inline-block;margin-top:20px;padding:12px 22px;border-radius:22px;background:#2D7BFF;color:#fff;text-decoration:none}</style></head>"
                + "<body><h1>" + esc(title) + "</h1><p>" + esc(text) + "</p><p><code>" + esc(uri == null ? "" : uri) + "</code></p>"
                + "<a href='" + esc(uri == null ? "about:blank" : uri) + "'>Zkusit znovu</a></body></html>";
        return "data:text/html;charset=utf-8," + Uri.encode(html);
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }

    private final class Progress implements GeckoSession.ProgressDelegate {
        private final Tab tab;

        Progress(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onPageStart(GeckoSession session, String url) {
            tab.progress = 0;
            tab.scrollY = 0;
            tab.translated = false;
            String host = url == null ? null : Uri.parse(url).getHost();
            if (host != null && !host.equals(tab.pageHost)) {
                tab.pageHost = host;
                applyZoom(tab);
            }
            if (url != null && !HOME.equals(url)) {
                tab.url = url;
                tab.started = true;
            }
            if (tab == current) {
                progress.setVisibility(HOME.equals(url) ? View.GONE : View.VISIBLE);
                updateHome();
                showBar();
                showUrl();
            }
        }

        @Override
        public void onPageStop(GeckoSession session, boolean success) {
            tab.progress = 100;
            if (tab == current) {
                progress.setVisibility(View.GONE);
                showUrl();
                main.postDelayed(() -> captureThumb(tab), 600);
            }
        }

        @Override
        public void onSessionStateChange(GeckoSession session, GeckoSession.SessionState state) {
            if (!tab.priv && state != null) tab.state = state.toString();
        }

        @Override
        public void onProgressChange(GeckoSession session, int p) {
            tab.progress = p;
            if (tab != current) return;
            progress.setProgress(p);
            progress.setVisibility(p < 100 && !isHome(tab) ? View.VISIBLE : View.GONE);
        }
    }

    private final class Hist implements GeckoSession.HistoryDelegate {
        private final Tab tab;

        Hist(Tab tab) {
            this.tab = tab;
        }

        /** Zpět/vpřed na úvodní stránku v historii panelu: teprve tady je jisté, že to není jen přechodné about:blank. */
        @Override
        public void onHistoryStateChange(GeckoSession session, GeckoSession.HistoryDelegate.HistoryList list) {
            if (list == null) return;
            int i = list.getCurrentIndex(), n = list.size();
            if (i < 0 || i >= n) return;
            // jen pohyb v existující historii (Zpět/vpřed), ne nově přidaná stránka
            boolean moved = n == tab.histSize && i != tab.histIndex;
            tab.histIndex = i;
            tab.histSize = n;
            String u = list.get(i).getUri();
            if (moved && HOME.equals(u) && !isHome(tab)) {
                tab.homeExpected = true;
                locationChanged(tab, u);
            }
        }

        @Override
        public GeckoResult<Boolean> onVisited(GeckoSession session, String url, String lastVisitedURL, int flags) {
            boolean top = (flags & VISIT_TOP_LEVEL) != 0;
            boolean redirect = (flags & (VISIT_REDIRECT_SOURCE | VISIT_REDIRECT_SOURCE_PERMANENT | VISIT_UNRECOVERABLE_ERROR)) != 0;
            if (top && !redirect && url != null && (url.startsWith("http://") || url.startsWith("https://"))
                    && prefHistory && !tab.priv) {
                history.visit(url, tab.title);
            }
            return GeckoResult.fromValue(true);
        }
    }

    private final class Content implements GeckoSession.ContentDelegate {
        private final Tab tab;

        Content(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onTitleChange(GeckoSession session, String title) {
            tab.title = title;
            if (!tab.priv && tab.url != null && title != null) history.setTitle(tab.url, title);
        }

        @Override
        public void onCloseRequest(GeckoSession session) {
            closeTab(tab);
        }

        @Override
        public void onFullScreen(GeckoSession session, boolean full) {
            if (tab != current) return;
            setFullScreen(full);
        }

        @Override
        public void onContextMenu(GeckoSession session, int screenX, int screenY, ContextElement element) {
            if (element != null) contextMenu(tab, element);
        }

        @Override
        public void onExternalResponse(GeckoSession session, WebResponse response) {
            // .xpi z addons.mozilla.org → nainstalovat jako rozšíření
            String type = null;
            if (response.headers != null) for (Map.Entry<String, String> e : response.headers.entrySet()) {
                if ("content-type".equalsIgnoreCase(e.getKey())) type = e.getValue();
            }
            if ((type != null && type.startsWith("application/x-xpinstall")) || Uri.parse(response.uri).getPath() != null
                    && Uri.parse(response.uri).getPath().endsWith(".xpi")) {
                try {
                    if (response.body != null) response.body.close();
                } catch (Exception ignored) {
                }
                Addons.setTop(BrowserActivity.this);
                Addons.installUrl(BrowserActivity.this, response.uri, ext -> refreshExtensions());
                return;
            }
            askNotifications();
            Downloader.save(BrowserActivity.this, response);
        }

        @Override
        public void onCrash(GeckoSession session) {
            recover(tab);
        }

        @Override
        public void onKill(GeckoSession session) {
            recover(tab);
        }
    }

    /** Oznámení o dokončeném stahování – na Androidu 13+ se jednou zeptá na povolení. */
    private void askNotifications() {
        if (Build.VERSION.SDK_INT < 33 || prefs.getBoolean("asked_notif", false)) return;
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        prefs.edit().putBoolean("asked_notif", true).apply();
        requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 41);
    }

    /** Proces se stránkou spadl nebo ho systém ukončil – panel dostane novou session. */
    private void recover(Tab tab) {
        GeckoSession old = tab.session;
        if (old != null) helper.detach(old);
        if (view.getSession() == old) view.releaseSession();
        tab.session = null;
        try {
            if (old != null && old.isOpen()) old.close();
        } catch (Exception ignored) {
        }
        if (tab == current) {
            ensure(tab);
            attachView(tab);
        }
    }

    private void setFullScreen(boolean full) {
        fullScreen = full;
        if (full) {
            findBar.setVisibility(View.GONE);
            applyBarVisibility();
        } else {
            applyBarVisibility();
            barHidden = true;
            showBar();
        }
        setSystemBarsHidden(full);
        updatePipParams(full);
        if (full && pipPending) {
            pipPending = false;
            main.postDelayed(this::enterPip, 300);
        }
    }

    private static final String ACTION_SEARCH = "cz.peki.web.SEARCH";

    /** Nabídka u označeného textu: navíc „Hledat“ (otevře vyhledávání v novém panelu). */
    private final class Selection extends BasicSelectionActionDelegate {
        private final Tab tab;

        Selection(Tab tab) {
            super(BrowserActivity.this);
            this.tab = tab;
        }

        @Override
        protected String[] getAllActions() {
            String[] a = super.getAllActions();
            String[] b = java.util.Arrays.copyOf(a, a.length + 1);
            b[a.length] = ACTION_SEARCH;
            return b;
        }

        @Override
        protected boolean isActionAvailable(String id) {
            if (ACTION_SEARCH.equals(id)) {
                return mSelection != null && mSelection.text != null && !mSelection.text.trim().isEmpty();
            }
            return super.isActionAvailable(id);
        }

        @Override
        protected void prepareAction(String id, android.view.MenuItem item) {
            if (ACTION_SEARCH.equals(id)) {
                item.setTitle("Hledat");
                return;
            }
            super.prepareAction(id, item);
        }

        @Override
        protected boolean performAction(String id, android.view.MenuItem item) {
            if (!ACTION_SEARCH.equals(id)) return super.performAction(id, item);
            String q = mSelection != null ? mSelection.text : null;
            if (mActionMode != null) mActionMode.finish();
            if (q == null || q.trim().isEmpty()) return true;
            String url;
            try {
                url = Prefs.searchUrl(BrowserActivity.this) + URLEncoder.encode(q.trim(), "UTF-8");
            } catch (UnsupportedEncodingException e) {
                return true;
            }
            Tab n = newTab(url, tab.priv);
            n.parent = tab;
            switchTo(n);
            return true;
        }
    }

    /** Panel, jehož zvuk hraje na pozadí (ovládání z oznámení a zamčené obrazovky). */
    private Tab bgTab;

    private final class Media implements MediaSession.Delegate {
        private final Tab tab;

        Media(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onActivated(GeckoSession session, MediaSession ms) {
            tab.media = ms;
        }

        @Override
        public void onDeactivated(GeckoSession session, MediaSession ms) {
            if (tab.media == ms) tab.media = null;
            tab.playing = false;
        }

        @Override
        public void onMetadata(GeckoSession session, MediaSession ms, MediaSession.Metadata meta) {
            if (meta == null) return;
            tab.mediaTitle = meta.title;
            tab.mediaArtist = meta.artist;
            if (tab == bgTab) {
                MediaService.title = mediaTitle(tab);
                MediaService.artist = meta.artist;
                MediaService.update(BrowserActivity.this, tab.playing, -1, -1, -1);
            }
        }

        @Override
        public void onPositionState(GeckoSession session, MediaSession ms, MediaSession.PositionState state) {
            if (state == null) return;
            tab.mediaDuration = state.duration;
            if (tab == bgTab) MediaService.update(BrowserActivity.this, tab.playing, state.duration, state.position, state.playbackRate);
        }

        @Override
        public void onPlay(GeckoSession session, MediaSession ms) {
            tab.media = ms;
            tab.playing = true;
            if (tab == bgTab) MediaService.update(BrowserActivity.this, true, -1, -1, -1);
        }

        @Override
        public void onPause(GeckoSession session, MediaSession ms) {
            tab.playing = false;
            if (tab == bgTab) MediaService.update(BrowserActivity.this, false, -1, -1, -1);
        }

        @Override
        public void onStop(GeckoSession session, MediaSession ms) {
            tab.playing = false;
            if (tab == bgTab) MediaService.update(BrowserActivity.this, false, -1, -1, -1);
        }

        @Override
        public void onFullscreen(GeckoSession session, MediaSession ms, boolean enabled, MediaSession.ElementMetadata meta) {
            if (enabled && meta != null && meta.width > 0 && meta.height > 0) {
                pipRatio = new android.util.Rational((int) meta.width, (int) meta.height);
                if (tab == current) updatePipParams(true);
            }
        }
    }

    // ------------------------------------------------------------------ dialogy stránky

    // ------------------------------------------------------------------ hesla (vyplňování přes Gecko)

    /** Dotazy Gecka na hesla, které čekají na odemčení otiskem. */
    private final List<Object[]> lockedFetches = new ArrayList<>();
    private TextView unlockChip;
    private final Runnable unlockTimeout = () -> finishLockedFetches(false);

    /** Úložiště přihlášení pro Gecko: hesla z Vault (jen v telefonu). Gecko podle nich vyplní formulář. */
    private final class Logins implements Autocomplete.StorageDelegate {
        @Override
        public GeckoResult<Autocomplete.LoginEntry[]> onLoginFetch(String domain) {
            Vault v = Vault.get(BrowserActivity.this);
            if (!v.hasForDomain(domain)) return GeckoResult.fromValue(new Autocomplete.LoginEntry[0]);
            if (v.lockOn() && !v.unlocked()) {
                // zamčeno: Gecko počká, až se odemkne (nebo do vypršení nabídky)
                GeckoResult<Autocomplete.LoginEntry[]> r = new GeckoResult<>();
                lockedFetches.add(new Object[]{domain, r});
                showUnlockChip();
                return r;
            }
            return GeckoResult.fromValue(entries(domain));
        }

        @Override
        public void onLoginUsed(Autocomplete.LoginEntry login, int usedFields) {
            Vault v = Vault.get(BrowserActivity.this);
            if (!v.unlocked()) return;
            try {
                Vault.Login l = v.byId(login.guid);
                if (l != null) v.used(l);
            } catch (Exception ignored) {
            }
        }
    }

    private Autocomplete.LoginEntry[] entries(String domain) {
        try {
            List<Vault.Login> list = Vault.get(this).forDomain(domain);
            Autocomplete.LoginEntry[] out = new Autocomplete.LoginEntry[list.size()];
            for (int i = 0; i < out.length; i++) {
                Vault.Login l = list.get(i);
                out[i] = new Autocomplete.LoginEntry.Builder()
                        .guid(l.id)
                        .origin(l.scheme + "://" + l.host)
                        // prázdné = platí pro jakýkoli cíl formuláře (importovaná hesla ho neznají)
                        .formActionOrigin("")
                        .username(l.user)
                        .password(l.pass)
                        .build();
            }
            return out;
        } catch (Exception e) {
            return new Autocomplete.LoginEntry[0];
        }
    }

    /** Nahoře nad stránkou „Odemknout hesla“ – po otisku Gecko přihlášení vyplní. */
    private void showUnlockChip() {
        if (isFinishing()) {
            finishLockedFetches(false);
            return;
        }
        if (unlockChip == null) {
            unlockChip = Ui.text(this, "Odemknout hesla", 15, Ui.TEXT);
            unlockChip.setGravity(Gravity.CENTER_VERTICAL);
            unlockChip.setCompoundDrawablePadding(dp(10));
            android.graphics.drawable.Drawable d = getDrawable(R.drawable.ic_key);
            if (d != null) {
                d = d.mutate();
                d.setTint(Ui.TEXT);
                d.setBounds(0, 0, dp(22), dp(22));
                unlockChip.setCompoundDrawables(d, null, null, null);
            }
            unlockChip.setPadding(dp(16), dp(10), dp(18), dp(10));
            unlockChip.setBackground(Ui.edged(this, Ui.RAL7021, dp(22)));
            unlockChip.setElevation(dp(6));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(10);
            webHolder.addView(unlockChip, lp);
            unlockChip.setOnClickListener(v -> {
                unlockChip.setVisibility(View.GONE);
                main.removeCallbacks(unlockTimeout);
                Auth.run(this, "Vyplnit přihlášení", () -> {
                    Vault.get(this).load();
                    finishLockedFetches(true);
                }, () -> finishLockedFetches(false));
            });
        }
        unlockChip.setVisibility(View.VISIBLE);
        unlockChip.bringToFront();
        main.removeCallbacks(unlockTimeout);
        main.postDelayed(unlockTimeout, 20000);
    }

    private void finishLockedFetches(boolean unlocked) {
        main.removeCallbacks(unlockTimeout);
        if (unlockChip != null) unlockChip.setVisibility(View.GONE);
        List<Object[]> l = new ArrayList<>(lockedFetches);
        lockedFetches.clear();
        for (Object[] f : l) {
            @SuppressWarnings("unchecked")
            GeckoResult<Autocomplete.LoginEntry[]> r = (GeckoResult<Autocomplete.LoginEntry[]>) f[1];
            r.complete(unlocked ? entries((String) f[0]) : new Autocomplete.LoginEntry[0]);
        }
    }

    private final class Prompts implements GeckoSession.PromptDelegate {
        private final Tab tab;

        Prompts(Tab tab) {
            this.tab = tab;
        }

        private android.app.AlertDialog.Builder dialog(String title, String message) {
            android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(BrowserActivity.this);
            if (title != null && !title.isEmpty()) b.setTitle(title);
            if (message != null && !message.isEmpty()) b.setMessage(message);
            return b;
        }

        /** Gecko poznal odeslané přihlášení – nabídne uložení do hesel PNetu. */
        @Override
        public GeckoResult<PromptResponse> onLoginSave(GeckoSession session,
                AutocompleteRequest<Autocomplete.LoginSaveOption> request) {
            if (request.options.length == 0 || !Prefs.pwSave(BrowserActivity.this) || tab.priv) {
                return GeckoResult.fromValue(request.dismiss());
            }
            Autocomplete.LoginEntry e = request.options[0].value;
            Uri o = Uri.parse(e.origin);
            String host = o.getHost() == null ? null : o.getHost().toLowerCase(java.util.Locale.ROOT);
            String scheme = o.getScheme() == null ? "https" : o.getScheme();
            if (host == null || e.password.isEmpty() || Vault.get(BrowserActivity.this).never().contains(host)) {
                return GeckoResult.fromValue(request.dismiss());
            }
            String user = e.username;
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            boolean update = e.guid != null && !e.guid.isEmpty();
            new android.app.AlertDialog.Builder(BrowserActivity.this)
                    .setTitle(update ? "Změnit uložené heslo?" : "Uložit heslo?")
                    .setMessage(displayUrl(host) + "\n" + (user.isEmpty() ? "(bez jména)" : user) + "\n••••••••")
                    .setPositiveButton(update ? "Změnit" : "Uložit", (d, w) -> Auth.run(BrowserActivity.this, "Uložit heslo pro " + host, () -> {
                        int r = Vault.get(BrowserActivity.this).put(host, scheme, user, e.password);
                        Toast.makeText(BrowserActivity.this, r == 0 ? "Heslo už je uložené" : r == 1 ? "Heslo uloženo" : "Heslo změněno",
                                Toast.LENGTH_SHORT).show();
                    }, null))
                    .setNeutralButton("Nikdy tady", (d, w) -> {
                        Vault.get(BrowserActivity.this).setNever(host, true);
                        Toast.makeText(BrowserActivity.this, "Na " + host + " se hesla nebudou nabízet k uložení", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("Teď ne", null)
                    // uloženo už je u nás – Gecku stačí odmítnutí (jinak by volal onLoginSave úložiště)
                    .setOnDismissListener(x -> res.complete(request.dismiss()))
                    .show();
            return res;
        }

        /** Víc uložených účtů pro web – výběr po klepnutí do pole. */
        @Override
        public GeckoResult<PromptResponse> onLoginSelect(GeckoSession session,
                AutocompleteRequest<Autocomplete.LoginSelectOption> request) {
            if (request.options.length == 0) return GeckoResult.fromValue(request.dismiss());
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            String[] names = new String[request.options.length];
            for (int i = 0; i < names.length; i++) {
                Autocomplete.LoginEntry e = request.options[i].value;
                String h = Uri.parse(e.origin).getHost();
                names[i] = (e.username.isEmpty() ? "(bez jména)" : e.username)
                        + (h != null && !h.equals(tab.pageHost) ? "  ·  " + h : "");
            }
            boolean[] chosen = {false};
            new android.app.AlertDialog.Builder(BrowserActivity.this)
                    .setTitle("Přihlásit jako")
                    .setItems(names, (d, w) -> {
                        chosen[0] = true;
                        res.complete(request.confirm(request.options[w]));
                    })
                    .setOnDismissListener(x -> {
                        if (!chosen[0]) res.complete(request.dismiss());
                    })
                    .show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onAlertPrompt(GeckoSession session, AlertPrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            dialog(prompt.title, prompt.message)
                    .setPositiveButton("OK", null)
                    .setOnDismissListener(x -> res.complete(prompt.dismiss()))
                    .show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onButtonPrompt(GeckoSession session, ButtonPrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            PromptResponse[] answer = {null};
            dialog(prompt.title, prompt.message)
                    .setPositiveButton("OK", (d, w) -> answer[0] = prompt.confirm(ButtonPrompt.Type.POSITIVE))
                    .setNegativeButton("Zrušit", (d, w) -> answer[0] = prompt.confirm(ButtonPrompt.Type.NEGATIVE))
                    .setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.dismiss()))
                    .show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onTextPrompt(GeckoSession session, TextPrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            EditText input = new EditText(BrowserActivity.this);
            input.setText(prompt.defaultValue);
            input.setSingleLine(true);
            FrameLayout box = new FrameLayout(BrowserActivity.this);
            box.setPadding(dp(20), dp(4), dp(20), 0);
            box.addView(input);
            PromptResponse[] answer = {null};
            dialog(prompt.title, prompt.message)
                    .setView(box)
                    .setPositiveButton("OK", (d, w) -> answer[0] = prompt.confirm(input.getText().toString()))
                    .setNegativeButton("Zrušit", null)
                    .setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.dismiss()))
                    .show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onAuthPrompt(GeckoSession session, AuthPrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            boolean onlyPassword = (prompt.authOptions.flags & AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD) != 0;
            LinearLayout box = new LinearLayout(BrowserActivity.this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(20), dp(4), dp(20), 0);
            EditText user = new EditText(BrowserActivity.this);
            user.setHint("Jméno");
            user.setSingleLine(true);
            user.setText(prompt.authOptions.username);
            EditText pass = new EditText(BrowserActivity.this);
            pass.setHint("Heslo");
            pass.setSingleLine(true);
            pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            if (!onlyPassword) box.addView(user);
            box.addView(pass);
            PromptResponse[] answer = {null};
            dialog(prompt.title != null ? prompt.title : "Přihlášení", prompt.message)
                    .setView(box)
                    .setPositiveButton("Přihlásit", (d, w) -> answer[0] = onlyPassword
                            ? prompt.confirm(pass.getText().toString())
                            : prompt.confirm(user.getText().toString(), pass.getText().toString()))
                    .setNegativeButton("Zrušit", null)
                    .setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.dismiss()))
                    .show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onChoicePrompt(GeckoSession session, ChoicePrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            List<ChoicePrompt.Choice> flat = new ArrayList<>();
            flatten(prompt.choices, flat);
            if (flat.isEmpty()) {
                res.complete(prompt.dismiss());
                return res;
            }
            String[] labels = new String[flat.size()];
            for (int i = 0; i < flat.size(); i++) labels[i] = flat.get(i).label;
            PromptResponse[] answer = {null};
            android.app.AlertDialog.Builder b = dialog(prompt.title, null);
            if (prompt.type == ChoicePrompt.Type.MULTIPLE) {
                boolean[] checked = new boolean[flat.size()];
                for (int i = 0; i < flat.size(); i++) checked[i] = flat.get(i).selected;
                b.setMultiChoiceItems(labels, checked, (d, which, on) -> checked[which] = on)
                        .setPositiveButton("OK", (d, w) -> {
                            List<ChoicePrompt.Choice> sel = new ArrayList<>();
                            for (int i = 0; i < flat.size(); i++) if (checked[i]) sel.add(flat.get(i));
                            answer[0] = prompt.confirm(sel.toArray(new ChoicePrompt.Choice[0]));
                        })
                        .setNegativeButton("Zrušit", null);
            } else {
                int sel = -1;
                for (int i = 0; i < flat.size(); i++) if (flat.get(i).selected) sel = i;
                b.setSingleChoiceItems(labels, sel, (d, which) -> {
                    answer[0] = prompt.confirm(flat.get(which));
                    d.dismiss();
                });
            }
            b.setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.dismiss())).show();
            return res;
        }

        private void flatten(ChoicePrompt.Choice[] in, List<ChoicePrompt.Choice> out) {
            if (in == null) return;
            for (ChoicePrompt.Choice c : in) {
                if (c.items != null) flatten(c.items, out);
                else if (!c.separator && !c.disabled) out.add(c);
            }
        }

        @Override
        public GeckoResult<PromptResponse> onDateTimePrompt(GeckoSession session, DateTimePrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            java.util.Calendar cal = java.util.Calendar.getInstance();
            String def = prompt.defaultValue == null ? "" : prompt.defaultValue;
            PromptResponse[] answer = {null};
            if (prompt.type == DateTimePrompt.Type.TIME) {
                int h = cal.get(java.util.Calendar.HOUR_OF_DAY), m = cal.get(java.util.Calendar.MINUTE);
                try {
                    String[] p = def.split(":");
                    h = Integer.parseInt(p[0]);
                    m = Integer.parseInt(p[1]);
                } catch (Exception ignored) {
                }
                android.app.TimePickerDialog d = new android.app.TimePickerDialog(BrowserActivity.this,
                        (v, hh, mm) -> answer[0] = prompt.confirm(String.format(java.util.Locale.ROOT, "%02d:%02d", hh, mm)), h, m, true);
                d.setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.dismiss()));
                d.show();
                return res;
            }
            int y = cal.get(java.util.Calendar.YEAR), mo = cal.get(java.util.Calendar.MONTH), da = cal.get(java.util.Calendar.DAY_OF_MONTH);
            try {
                String[] p = def.split("[-T]");
                y = Integer.parseInt(p[0]);
                mo = Integer.parseInt(p[1]) - 1;
                if (p.length > 2) da = Integer.parseInt(p[2]);
            } catch (Exception ignored) {
            }
            boolean withTime = prompt.type == DateTimePrompt.Type.DATETIME_LOCAL;
            boolean month = prompt.type == DateTimePrompt.Type.MONTH;
            android.app.DatePickerDialog d = new android.app.DatePickerDialog(BrowserActivity.this, (v, yy, mm, dd) -> {
                String date = month ? String.format(java.util.Locale.ROOT, "%04d-%02d", yy, mm + 1)
                        : String.format(java.util.Locale.ROOT, "%04d-%02d-%02d", yy, mm + 1, dd);
                if (!withTime) {
                    answer[0] = prompt.confirm(date);
                    return;
                }
                answer[0] = prompt.confirm(date + "T12:00");
            }, y, mo, da);
            d.setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.dismiss()));
            d.show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onFilePrompt(GeckoSession session, FilePrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE);
            // jen skutečné MIME typy (web může poslat i přípony jako „.jpg“ – výběr by pak nic neukázal)
            List<String> types = new ArrayList<>();
            if (prompt.mimeTypes != null) for (String t : prompt.mimeTypes) {
                if (t != null && t.contains("/")) types.add(t.trim());
            }
            if (types.size() == 1) {
                i.setType(types.get(0));
            } else {
                i.setType("*/*");
                if (types.size() > 1) i.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
            }
            if (prompt.type == FilePrompt.Type.MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            filePrompt = prompt;
            fileResult = res;
            try {
                startActivityForResult(i, REQ_FILE);
            } catch (ActivityNotFoundException e) {
                filePrompt = null;
                fileResult = null;
                res.complete(prompt.dismiss());
            }
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onPopupPrompt(GeckoSession session, PopupPrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            if (Prefs.popups(BrowserActivity.this)) {
                res.complete(prompt.confirm(AllowOrDeny.ALLOW));
                return res;
            }
            PromptResponse[] answer = {null};
            dialog("Web chce otevřít nové okno", prompt.targetUri)
                    .setPositiveButton("Povolit", (d, w) -> answer[0] = prompt.confirm(AllowOrDeny.ALLOW))
                    .setNegativeButton("Zakázat", (d, w) -> answer[0] = prompt.confirm(AllowOrDeny.DENY))
                    .setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.confirm(AllowOrDeny.DENY)))
                    .show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onBeforeUnloadPrompt(GeckoSession session, BeforeUnloadPrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            PromptResponse[] answer = {null};
            dialog("Opustit stránku?", "Změny, které jsi udělal, se možná neuloží.")
                    .setPositiveButton("Opustit", (d, w) -> answer[0] = prompt.confirm(AllowOrDeny.ALLOW))
                    .setNegativeButton("Zůstat", (d, w) -> answer[0] = prompt.confirm(AllowOrDeny.DENY))
                    .setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.confirm(AllowOrDeny.DENY)))
                    .show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onRepostConfirmPrompt(GeckoSession session, RepostConfirmPrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            PromptResponse[] answer = {null};
            dialog("Odeslat formulář znovu?", "Stránka znovu pošle data, která jsi už odeslal (třeba objednávku).")
                    .setPositiveButton("Odeslat", (d, w) -> answer[0] = prompt.confirm(AllowOrDeny.ALLOW))
                    .setNegativeButton("Zrušit", (d, w) -> answer[0] = prompt.confirm(AllowOrDeny.DENY))
                    .setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.confirm(AllowOrDeny.DENY)))
                    .show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onSharePrompt(GeckoSession session, SharePrompt prompt) {
            StringBuilder text = new StringBuilder();
            if (prompt.text != null) text.append(prompt.text);
            if (prompt.uri != null) {
                if (text.length() > 0) text.append('\n');
                text.append(prompt.uri);
            }
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.toString());
            if (prompt.title != null) send.putExtra(Intent.EXTRA_SUBJECT, prompt.title);
            try {
                startActivity(Intent.createChooser(send, null));
                return GeckoResult.fromValue(prompt.confirm(SharePrompt.Result.SUCCESS));
            } catch (Exception e) {
                return GeckoResult.fromValue(prompt.confirm(SharePrompt.Result.FAILURE));
            }
        }
    }

    private GeckoSession.PromptDelegate.FilePrompt filePrompt;
    private GeckoResult<GeckoSession.PromptDelegate.PromptResponse> fileResult;

    // ------------------------------------------------------------------ jen HTTPS

    /** Weby, kde uživatel v tomhle spuštění povolil nezabezpečené http. */
    private final java.util.Set<String> httpAllowed = new java.util.HashSet<>();

    /** Adresu http převede na https (když je zapnuté „Jen HTTPS“). Vrací true, pokud přesměrovala. */
    private boolean httpsUpgrade(Tab tab, Uri uri, boolean redirect) {
        if (!Prefs.httpsOnly(this)) return false;
        String host = uri.getHost();
        if (host == null || httpAllowed.contains(host) || isLocal(host)) return false;
        if (redirect && host.equals(tab.upgradedHost)) {
            // web sám přesměroval https zpátky na http → https neumí
            tab.upgradedHost = null;
            main.post(() -> askHttp(tab, uri));
            return true;
        }
        tab.upgradedHost = host;
        String https = uri.buildUpon().scheme("https").build().toString();
        main.post(() -> {
            tab.url = https;
            if (tab.session != null) tab.session.loadUri(https);
        });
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
                    load(tab, http.toString());
                })
                .setNegativeButton("Zpět", (d, w) -> {
                    if (tab.canBack && tab.session != null) tab.session.goBack();
                })
                .show();
    }

    // ------------------------------------------------------------------ dotyky: obnovit tažením dolů, tah od okraje

    private float pullStartY = -1;
    private View pullIcon;
    /** Stav pro aktuální dotyk: 0 = zjišťuje se, 1 = smí se táhnout, -1 = ne (stránka není nahoře). */
    private int pullAllowed;

    private float edgeX = -1;
    private int edgeSide;      // -1 levý okraj (zpět), 1 pravý (vpřed)
    private TextView edgeArrow;

    /** Tah od okraje displeje: zleva zpět, zprava vpřed v historii stránky. */
    private void onEdgeTouch(MotionEvent ev) {
        int width = view.getWidth();
        Tab t = current;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                edgeX = -1;
                if (!Prefs.edgeSwipe(this)) return;
                if (ev.getX() < dp(22) && !gestureNav()) {
                    edgeX = ev.getX();
                    edgeSide = -1;
                } else if (ev.getX() > width - dp(22)) {
                    edgeX = ev.getX();
                    edgeSide = 1;
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (edgeX < 0) return;
                float dx = (ev.getX() - edgeX) * -edgeSide;
                showEdge(dx < 0 ? 0 : dx);
                break;
            case MotionEvent.ACTION_UP: {
                if (edgeX < 0) return;
                float d = (ev.getX() - edgeX) * -edgeSide;
                if (d > width * 0.25f && t != null && t.session != null) {
                    if (edgeSide < 0 && t.canBack) t.session.goBack();
                    else if (edgeSide > 0 && t.canForward) t.session.goForward();
                }
                edgeX = -1;
                showEdge(0);
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                edgeX = -1;
                showEdge(0);
                break;
        }
    }

    private void showEdge(float d) {
        if (edgeArrow == null) {
            edgeArrow = Ui.text(this, "", 22, Ui.TEXT);
            edgeArrow.setGravity(Gravity.CENTER);
            edgeArrow.setBackground(Ui.round(0xE01E2026, dp(24)));
            edgeArrow.setElevation(dp(6));
            webHolder.addView(edgeArrow, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER_VERTICAL));
        }
        if (d < dp(12)) {
            edgeArrow.setVisibility(View.GONE);
            return;
        }
        boolean can = current != null && (edgeSide < 0 ? current.canBack : current.canForward);
        edgeArrow.setText(edgeSide < 0 ? "‹" : "›");
        edgeArrow.setTextColor(can ? Ui.TEXT : Ui.TEXT_DIM);
        edgeArrow.setVisibility(View.VISIBLE);
        float shift = Math.min(d * 0.4f, dp(56));
        edgeArrow.setTranslationX(edgeSide < 0 ? shift - dp(48) : webHolder.getWidth() - shift);
        edgeArrow.setAlpha(Math.min(1f, d / (view.getWidth() * 0.25f)));
        edgeArrow.setScaleX(d > view.getWidth() * 0.25f ? 1.15f : 1f);
        edgeArrow.setScaleY(edgeArrow.getScaleX());
    }

    /** Navigace gesty – levý okraj patří systémovému „zpět“ (to v prohlížeči stejně vrací stránku). */
    private boolean gestureNav() {
        try {
            return android.provider.Settings.Secure.getInt(getContentResolver(), "navigation_mode", 0) == 2;
        } catch (Exception e) {
            return false;
        }
    }

    private void edgeExclusion(View w) {
        if (Build.VERSION.SDK_INT < 29 || !Prefs.edgeSwipe(this) || !gestureNav()) return;
        // pravý okraj (vpřed) vyjmout ze systémového gesta „zpět“ – max. 200 dp výšky uprostřed
        int h = w.getHeight(), band = dp(200);
        List<android.graphics.Rect> r = new ArrayList<>();
        r.add(new android.graphics.Rect(w.getWidth() - dp(24), (h - band) / 2, w.getWidth(), (h + band) / 2));
        w.setSystemGestureExclusionRects(r);
    }

    private void onWebTouch(MotionEvent ev) {
        onEdgeTouch(ev);
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) onPageTouchEnd();
        if (!Prefs.pullRefresh(this) || current == null || isHome(current)) return;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pullStartY = -1;
                pullAllowed = -1;
                if (ev.getPointerCount() > 1) break;
                pullStartY = ev.getY();
                pullAllowed = 0;    // odpověď Gecka (je stránka nahoře?) přijde v PGeckoView
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                pullAllowed = -1;
                showPull(0);
                break;
            case MotionEvent.ACTION_MOVE: {
                if (pullStartY < 0) break;
                float dy = ev.getY() - pullStartY;
                if (current.scrollY > 0 || dy < -dp(8)) {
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
                    if (current.session != null) current.session.reload();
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
    }

    private void showPull(float dy) {
        if (pullIcon == null) {
            ImageView iv = new ImageView(this);
            iv.setImageResource(R.drawable.ic_refresh);
            iv.setColorFilter(Ui.TEXT);
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setBackground(Ui.edged(BrowserActivity.this, Ui.TILE, dp(22)));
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
        int cur = Prefs.zoomFor(this, host);
        int[] now = {cur};
        bar.setProgress(Math.max(0, Math.min(15, (cur - 50) / 10)));
        bar.setProgressTintList(ColorStateList.valueOf(Ui.TEXT));
        bar.setThumbTintList(ColorStateList.valueOf(Ui.TEXT));
        val.setText("Písmo: " + cur + " %");
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar sb, int p, boolean user) {
                int z = 50 + p * 10;
                now[0] = z;
                val.setText("Písmo: " + z + " %");
                Gecko.zoom(z);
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
                    if (!t.priv) Prefs.setZoomFor(this, host, now[0]);
                })
                .setNeutralButton("Výchozí", (d, w) -> {
                    Prefs.setZoomFor(this, host, Prefs.textZoom(this));
                    Gecko.zoom(Prefs.textZoom(this));
                })
                .setNegativeButton("Jen teď", null)
                .show();
    }

    // ------------------------------------------------------------------ nastavení webu

    /** Všechno pro jeden web: písmo, oprávnění, schované prvky, blokování reklam, data webu. */
    private void siteSettings(Tab t, String host) {
        android.app.Dialog d = new android.app.Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.RAL7015);
        bg.setStroke(Math.max(1, dp(1)), Ui.EDGE);
        bg.setCornerRadii(new float[]{dp(28), dp(28), dp(28), dp(28), 0, 0, 0, 0});
        root.setBackground(bg);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        Bitmap ic = Bookmarks.get(this).icon(host);
        if (ic != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(ic);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(24), dp(24));
            ilp.rightMargin = dp(12);
            head.addView(iv, ilp);
        }
        head.addView(Ui.line(this, displayUrl(host), 20, Ui.TEXT), new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(head);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.edged(BrowserActivity.this, Ui.RAL7021, dp(20)));
        card.setPadding(0, dp(4), 0, dp(4));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(14);
        root.addView(card, clp);

        // písmo
        siteRow(card, "Velikost písma", Prefs.zoomFor(this, host) + " %", () -> {
            d.dismiss();
            askZoom();
        });

        // vestavěné blokování reklam – vypnutí pro web
        if (Prefs.adblock(this)) {
            boolean off = AdFilters.noBlock(this, host);
            siteRow(card, "Blokovat reklamy", off ? "vypnuto" : "zapnuto", () -> {
                AdFilters.get(this).setNoBlock(host, !off);
                Toast.makeText(this, off ? "Na " + displayUrl(host) + " se zase blokuje" : "Na " + displayUrl(host) + " se neblokuje",
                        Toast.LENGTH_SHORT).show();
                d.dismiss();
                if (t.session != null) t.session.reload();
            });
        }

        // blokování reklam (uBO – vypnutí pro web je v jeho okně)
        WebExtension ubo = exts.get(Addons.UBO_ID);
        if (ubo != null) {
            WebExtension.Action a = actionFor(ubo.id);
            String badge = a != null && a.badgeText != null && !a.badgeText.isEmpty() ? "zablokováno " + a.badgeText : "uBlock Origin";
            siteRow(card, "Blokování reklam", badge, () -> {
                d.dismiss();
                clickExtension(ubo.id);
            });
        }

        // schované prvky
        int hidden = Prefs.hiddenFor(this, host).size();
        siteRow(card, "Schované prvky", hidden == 0 ? "žádné" : String.valueOf(hidden), hidden == 0 ? () -> {
            d.dismiss();
            onMenu(29);
        } : () -> new android.app.AlertDialog.Builder(this)
                .setMessage("Ukázat na " + displayUrl(host) + " zase všechny schované prvky? Projeví se po obnovení stránky.")
                .setPositiveButton("Ukázat", (x, w) -> {
                    Prefs.hidden(this).edit().remove(host.startsWith("www.") ? host.substring(4) : host).apply();
                    d.dismiss();
                    if (t.session != null) t.session.reload();
                })
                .setNegativeButton("Zrušit", null)
                .show());

        // oprávnění
        SharedPreferences sp = Prefs.perms(this);
        for (String type : new String[]{"camera", "mic", "location", "drm"}) {
            String key = host + "|" + type;
            if (!sp.contains(key)) continue;
            boolean allow = sp.getBoolean(key, false);
            String label = PERM_NAMES.get(type);
            label = label.substring(0, 1).toUpperCase() + label.substring(1);
            siteRow(card, label, allow ? "povoleno" : "zakázáno", () -> {
                sp.edit().remove(key).apply();
                Toast.makeText(this, "Příště se web zeptá znovu", Toast.LENGTH_SHORT).show();
                d.dismiss();
            });
        }

        // data webu
        siteRow(card, "Smazat cookies a data webu", "odhlásí tě", () -> new android.app.AlertDialog.Builder(this)
                .setMessage("Smazat cookies a uložená data " + displayUrl(host) + "? Web tě odhlásí.")
                .setPositiveButton("Smazat", (x, w) -> runtime.getStorageController().clearDataFromBaseDomain(host,
                                StorageController.ClearFlags.COOKIES | StorageController.ClearFlags.SITE_DATA
                                        | StorageController.ClearFlags.DOM_STORAGES | StorageController.ClearFlags.AUTH_SESSIONS)
                        .accept(v -> {
                            Toast.makeText(this, "Smazáno", Toast.LENGTH_SHORT).show();
                            d.dismiss();
                            if (t.session != null) t.session.reload();
                        }, e -> Toast.makeText(this, "Nepovedlo se", Toast.LENGTH_SHORT).show()))
                .setNegativeButton("Zrušit", null)
                .show());

        d.setContentView(root);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(0.5f);
            w.setWindowAnimations(android.R.style.Animation_InputMethod);
        }
        d.show();
    }

    private void siteRow(LinearLayout parent, String label, String value, Runnable click) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(18), 0, dp(18), 0);
        r.setClickable(true);
        r.addView(Ui.line(this, label, 15, Ui.TEXT), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView v = Ui.line(this, value + "  ›", 14, Ui.TEXT_DIM);
        v.setPadding(dp(10), 0, 0, 0);
        r.addView(v);
        r.setOnClickListener(x -> click.run());
        parent.addView(r, new LinearLayout.LayoutParams(-1, dp(50)));
    }

    // ------------------------------------------------------------------ oprávnění webů

    private static final Map<String, String> PERM_NAMES = new HashMap<>();

    static {
        PERM_NAMES.put("camera", "kameru");
        PERM_NAMES.put("mic", "mikrofon");
        PERM_NAMES.put("location", "polohu");
        PERM_NAMES.put("drm", "přehrávání chráněného obsahu (DRM)");
    }

    private interface OnAllowed {
        void done(java.util.Set<String> allowed);
    }

    private final class Perms implements GeckoSession.PermissionDelegate {
        private final Tab tab;

        Perms(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onAndroidPermissionsRequest(GeckoSession session, String[] permissions, Callback callback) {
            if (permissions == null || permissions.length == 0) {
                callback.grant();
                return;
            }
            needRuntime(permissions, ok -> {
                if (ok) callback.grant();
                else callback.reject();
            });
        }

        @Override
        public GeckoResult<Integer> onContentPermissionRequest(GeckoSession session, ContentPermission perm) {
            String host = perm.uri == null ? null : Uri.parse(perm.uri).getHost();
            String type;
            switch (perm.permission) {
                case PERMISSION_GEOLOCATION:
                    type = "location";
                    break;
                case PERMISSION_MEDIA_KEY_SYSTEM_ACCESS:
                    type = "drm";
                    break;
                case PERMISSION_AUTOPLAY_INAUDIBLE:
                    return GeckoResult.fromValue(ContentPermission.VALUE_ALLOW);
                case PERMISSION_STORAGE_ACCESS:
                    // cookies vloženého webu (přihlašování přes cizí okno) – jen když jsou cookies třetích stran zapnuté
                    return GeckoResult.fromValue(Prefs.thirdPartyCookies(BrowserActivity.this)
                            ? ContentPermission.VALUE_ALLOW : ContentPermission.VALUE_DENY);
                default:
                    return GeckoResult.fromValue(ContentPermission.VALUE_DENY);
            }
            if (host == null) return GeckoResult.fromValue(ContentPermission.VALUE_DENY);
            GeckoResult<Integer> res = new GeckoResult<>();
            askPermission(tab, host, new String[]{type}, allowed ->
                    res.complete(allowed.contains(type) ? ContentPermission.VALUE_ALLOW : ContentPermission.VALUE_DENY));
            return res;
        }

        @Override
        public void onMediaPermissionRequest(GeckoSession session, String uri, MediaSource[] video, MediaSource[] audio, MediaCallback callback) {
            String host = uri == null ? null : Uri.parse(uri).getHost();
            List<String> types = new ArrayList<>();
            if (video != null && video.length > 0) types.add("camera");
            if (audio != null && audio.length > 0) types.add("mic");
            if (host == null || types.isEmpty()) {
                callback.reject();
                return;
            }
            askPermission(tab, host, types.toArray(new String[0]), allowed -> {
                MediaSource v = allowed.contains("camera") && video != null && video.length > 0 ? pickCamera(video) : null;
                MediaSource a = allowed.contains("mic") && audio != null && audio.length > 0 ? audio[0] : null;
                if (v == null && a == null) callback.reject();
                else callback.grant(v, a);
            });
        }

        private MediaSource pickCamera(MediaSource[] video) {
            for (MediaSource m : video) if (m.name != null && m.name.toLowerCase().contains("front")) return m;
            return video[0];
        }
    }

    /** Zeptá se (nebo použije zapamatovanou volbu) na oprávnění pro web. */
    private void askPermission(Tab tab, String host, String[] types, OnAllowed done) {
        SharedPreferences sp = Prefs.perms(this);
        java.util.Set<String> allowed = new java.util.HashSet<>();
        List<String> ask = new ArrayList<>();
        for (String t : types) {
            String key = host + "|" + t;
            if (!tab.priv && sp.contains(key)) {
                if (sp.getBoolean(key, false)) allowed.add(t);
            } else {
                ask.add(t);
            }
        }
        if (ask.isEmpty()) {
            done.done(allowed);
            return;
        }
        StringBuilder what = new StringBuilder();
        for (int i = 0; i < ask.size(); i++) {
            if (i > 0) what.append(i == ask.size() - 1 ? " a " : ", ");
            what.append(PERM_NAMES.get(ask.get(i)));
        }
        android.widget.CheckBox remember = new android.widget.CheckBox(this);
        remember.setText("Zapamatovat pro tenhle web");
        remember.setChecked(true);
        remember.setTextColor(Ui.TEXT);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(18), dp(4), dp(18), 0);
        if (!tab.priv) box.addView(remember);
        boolean[] answered = {false};
        new android.app.AlertDialog.Builder(this)
                .setTitle(displayUrl(host) + " chce použít " + what)
                .setView(box)
                .setPositiveButton("Povolit", (d, w) -> {
                    answered[0] = true;
                    for (String t : ask) {
                        allowed.add(t);
                        if (!tab.priv && remember.isChecked()) sp.edit().putBoolean(host + "|" + t, true).apply();
                    }
                    done.done(allowed);
                })
                .setNegativeButton("Zakázat", (d, w) -> {
                    answered[0] = true;
                    if (!tab.priv && remember.isChecked()) for (String t : ask) sp.edit().putBoolean(host + "|" + t, false).apply();
                    done.done(allowed);
                })
                .setOnDismissListener(d -> {
                    if (!answered[0]) done.done(allowed);
                })
                .show();
    }

    private interface OnOk {
        void done(boolean ok);
    }

    private static final int REQ_PERM = 40;
    private OnOk pendingPerm;

    /** Systémová oprávnění Androidu (kamera, mikrofon, poloha) – zeptá se jen poprvé. */
    private void needRuntime(String[] perms, OnOk done) {
        List<String> missing = new ArrayList<>();
        for (String p : perms) if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (missing.isEmpty()) {
            done.done(true);
            return;
        }
        if (pendingPerm != null) pendingPerm.done(false);
        pendingPerm = done;
        requestPermissions(missing.toArray(new String[0]), REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req != REQ_PERM || pendingPerm == null) return;
        boolean ok = results.length > 0;
        for (int i = 0; i < results.length; i++) {
            // MODIFY_AUDIO_SETTINGS je „normal“ – nevadí, když chybí v odpovědi
            if (results[i] != android.content.pm.PackageManager.PERMISSION_GRANTED
                    && !android.Manifest.permission.MODIFY_AUDIO_SETTINGS.equals(perms[i])
                    && !android.Manifest.permission.ACCESS_FINE_LOCATION.equals(perms[i])) ok = false;
        }
        OnOk d = pendingPerm;
        pendingPerm = null;
        d.done(ok);
    }

    // ------------------------------------------------------------------ rozšíření

    /** Zapnutá rozšíření (bez vestavěného pomocníka) podle id. */
    private final Map<String, WebExtension> exts = new LinkedHashMap<>();
    /** Výchozí stav tlačítek rozšíření; stav pro panel (počítadlo uBO) je v Tab.actions. */
    private final Map<String, WebExtension.Action> defaultActions = new HashMap<>();

    private void refreshExtensions() {
        controller.list().accept(list -> {
            exts.clear();
            if (list != null) {
                for (WebExtension e : list) {
                    if (e.isBuiltIn || !e.metaData.enabled) continue;
                    exts.put(e.id, e);
                    e.setActionDelegate(actionDelegate);
                    e.setTabDelegate(tabDelegate);
                }
            }
            defaultActions.keySet().retainAll(exts.keySet());
            for (Tab t : tabs) {
                t.actions.keySet().retainAll(exts.keySet());
                if (t.session != null && t.session.isOpen()) attachExtensions(t.session);
            }
        }, e -> { });
    }

    private void attachExtensions(GeckoSession s) {
        for (WebExtension e : exts.values()) {
            s.getWebExtensionController().setActionDelegate(e, actionDelegate);
            s.getWebExtensionController().setTabDelegate(e, sessionTabDelegate);
        }
    }

    private WebExtension.Action actionFor(String id) {
        WebExtension.Action a = current != null ? current.actions.get(id) : null;
        WebExtension.Action d = defaultActions.get(id);
        if (a == null) return d;
        return d != null ? a.withDefault(d) : a;
    }

    private void clickExtension(String id) {
        WebExtension.Action a = current != null ? current.actions.get(id) : null;
        if (a == null) a = defaultActions.get(id);
        if (a == null) return;
        hideKeyboard();
        a.click();
    }

    private final WebExtension.ActionDelegate actionDelegate = new WebExtension.ActionDelegate() {
        @Override
        public void onBrowserAction(WebExtension ext, GeckoSession session, WebExtension.Action action) {
            if (session == null) {
                defaultActions.put(ext.id, action);
            } else {
                Tab t = tabOf(session);
                if (t != null) t.actions.put(ext.id, action);
            }
        }

        @Override
        public GeckoResult<GeckoSession> onTogglePopup(WebExtension ext, WebExtension.Action action) {
            if (popup != null) {
                popup.dismiss();
                return null;
            }
            return openPopup();
        }

        @Override
        public GeckoResult<GeckoSession> onOpenPopup(WebExtension ext, WebExtension.Action action) {
            if (popup != null) popup.dismiss();
            return openPopup();
        }
    };

    /** Nový panel z rozšíření (nastavení uBO, záznamník požadavků …). */
    private final WebExtension.TabDelegate tabDelegate = new WebExtension.TabDelegate() {
        @Override
        public GeckoResult<GeckoSession> onNewTab(WebExtension source, WebExtension.CreateTabDetails details) {
            if (popup != null) popup.dismiss();
            Tab t = newTab(details != null && details.url != null ? details.url : HOME, current != null && current.priv);
            GeckoSession s = makeSession(t);
            whenOpen(s, () -> attachExtensions(s));
            if (details == null || !Boolean.FALSE.equals(details.active)) switchTo(t);
            return GeckoResult.fromValue(s);
        }

        @Override
        public void onOpenOptionsPage(WebExtension source) {
            if (source.metaData.optionsPageUrl != null) switchTo(newTab(source.metaData.optionsPageUrl));
        }
    };

    private final WebExtension.SessionTabDelegate sessionTabDelegate = new WebExtension.SessionTabDelegate() {
        @Override
        public GeckoResult<AllowOrDeny> onCloseTab(WebExtension source, GeckoSession session) {
            Tab t = tabOf(session);
            if (t != null) closeTab(t);
            return GeckoResult.fromValue(AllowOrDeny.ALLOW);
        }

        @Override
        public GeckoResult<AllowOrDeny> onUpdateTab(WebExtension ext, GeckoSession session, WebExtension.UpdateTabDetails details) {
            Tab t = tabOf(session);
            if (t != null && Boolean.TRUE.equals(details.active)) switchTo(t);
            return GeckoResult.fromValue(AllowOrDeny.ALLOW);
        }
    };

    /** Vyskakovací okno rozšíření jako panel zdola. */
    private GeckoResult<GeckoSession> openPopup() {
        GeckoSession s = new GeckoSession(new GeckoSessionSettings.Builder()
                .usePrivateMode(current != null && current.priv).build());
        s.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onCloseRequest(GeckoSession session) {
                if (popup != null) popup.dismiss();
            }
        });
        s.setPromptDelegate(new Prompts(current));
        s.open(runtime);

        org.mozilla.geckoview.GeckoView pv = new org.mozilla.geckoview.GeckoView(this);
        pv.setSession(s);

        android.app.Dialog d = new android.app.Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        d.setContentView(pv);
        android.view.Window w = d.getWindow();
        if (w != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Ui.RAL7015);
            bg.setCornerRadii(new float[]{dp(20), dp(20), dp(20), dp(20), 0, 0, 0, 0});
            w.setBackgroundDrawable(bg);
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, (int) (getResources().getDisplayMetrics().heightPixels * 0.75f));
        }
        d.setOnDismissListener(x -> {
            pv.releaseSession();
            s.close();
            if (popup == d) popup = null;
        });
        popup = d;
        d.show();
        return GeckoResult.fromValue(s);
    }

    // ------------------------------------------------------------------ obraz v obraze

    private android.util.Rational pipRatio = new android.util.Rational(16, 9);

    private boolean canPip() {
        return getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    private android.app.PictureInPictureParams pipParams(boolean auto) {
        android.util.Rational r = pipRatio;
        double v = r.doubleValue();
        if (v > 2.39) r = new android.util.Rational(239, 100);
        if (v < 1 / 2.39) r = new android.util.Rational(100, 239);
        android.app.PictureInPictureParams.Builder b = new android.app.PictureInPictureParams.Builder().setAspectRatio(r);
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(auto).setSeamlessResizeEnabled(true);
        return b.build();
    }

    /** Na Androidu 12+ přejde video na celé obrazovce do okénka samo, když odejdeš z aplikace. */
    private void updatePipParams(boolean fullscreenVideo) {
        if (!canPip()) return;
        try {
            setPictureInPictureParams(pipParams(fullscreenVideo));
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (fullScreen && Build.VERSION.SDK_INT < 31 && canPip()) enterPip();
    }

    private void enterPip() {
        try {
            enterPictureInPictureMode(pipParams(fullScreen));
        } catch (Exception ignored) {
        }
    }

    /** Obraz v obraze ručně: video na celou obrazovku stránky a do okénka. {@code marked} = video vybrané podržením. */
    private void startPip(boolean marked) {
        if (!canPip()) {
            Toast.makeText(this, "Telefon obraz v obraze neumí", Toast.LENGTH_SHORT).show();
            return;
        }
        JSONObject msg = new JSONObject();
        try {
            msg.put("cmd", "pip");
            msg.put("marked", marked);
        } catch (Exception ignored) {
        }
        helper.request(current != null ? current.session : null, msg, r -> {
            String err = Helper.errorOf(r);
            JSONObject o = r instanceof JSONObject ? (JSONObject) r : null;
            if (err != null || o == null || !o.optBoolean("found")) {
                Toast.makeText(this, err != null ? "Obraz v obraze: " + err : "Na stránce není video", Toast.LENGTH_SHORT).show();
                return;
            }
            int w = o.optInt("w"), h = o.optInt("h");
            if (w > 0 && h > 0) pipRatio = new android.util.Rational(w, h);
            if (fullScreen) {
                enterPip();
                return;
            }
            pipPending = true;
            // kdyby stránka celou obrazovku nepovolila, okénko i tak
            main.postDelayed(() -> {
                if (pipPending) {
                    pipPending = false;
                    enterPip();
                }
            }, 1200);
        });
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, android.content.res.Configuration cfg) {
        super.onPictureInPictureModeChanged(inPip, cfg);
        if (!inPip && !hasWindowFocus() && current != null && current.media != null) {
            // okénko zavřené – video zastavit
            current.media.pause();
        }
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

    // ------------------------------------------------------------------ výsledky z jiných obrazovek

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_QR) {
            String text = res == RESULT_OK && data != null ? data.getStringExtra("text") : null;
            if (text != null && !text.trim().isEmpty()) {
                urlField.clearFocus();
                go(text.trim());
            }
            return;
        }
        if (req == REQ_FILE) {
            GeckoSession.PromptDelegate.FilePrompt p = filePrompt;
            GeckoResult<GeckoSession.PromptDelegate.PromptResponse> r = fileResult;
            filePrompt = null;
            fileResult = null;
            if (p == null || r == null) return;
            if (res != RESULT_OK || data == null) {
                r.complete(p.dismiss());
                return;
            }
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (uris.isEmpty()) {
                r.complete(p.dismiss());
                return;
            }
            // Gecko potřebuje skutečný soubor – obsah z výběru (content://) se zkopíruje do mezipaměti
            new Thread(() -> {
                List<Uri> files = new ArrayList<>();
                for (Uri u : uris) {
                    Uri f = toUploadFile(u);
                    if (f != null) files.add(f);
                }
                main.post(() -> {
                    if (files.isEmpty()) {
                        Toast.makeText(this, "Soubor se nepodařilo načíst", Toast.LENGTH_SHORT).show();
                        r.complete(p.dismiss());
                    } else if (files.size() == 1) {
                        r.complete(p.confirm(this, files.get(0)));
                    } else {
                        r.complete(p.confirm(this, files.toArray(new Uri[0])));
                    }
                });
            }).start();
        } else if ((req == REQ_HISTORY || req == REQ_BOOKMARKS) && res == RESULT_OK && data != null) {
            String url = data.getStringExtra(HistoryActivity.EXTRA_URL);
            if (url == null) return;
            if (data.getBooleanExtra(HistoryActivity.EXTRA_NEW_TAB, false)) {
                switchTo(newTab(url));
            } else {
                load(current, url);
            }
        }
    }

    /** Zkopíruje vybraný soubor do mezipaměti (se stejným jménem, kvůli příponě) a vrátí file:// adresu. */
    private Uri toUploadFile(Uri uri) {
        if ("file".equals(uri.getScheme())) return uri;
        String name = null;
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        }
        if (name == null || name.isEmpty()) {
            String ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(getContentResolver().getType(uri));
            name = "soubor" + (ext != null ? "." + ext : "");
        }
        name = name.replaceAll("[/\\\\]", "_");
        java.io.File dir = new java.io.File(getCacheDir(), "uploads/" + System.nanoTime());
        if (!dir.mkdirs()) return null;
        java.io.File f = new java.io.File(dir, name);
        try (java.io.InputStream in = getContentResolver().openInputStream(uri);
             java.io.OutputStream out = new java.io.FileOutputStream(f)) {
            if (in == null) return null;
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception e) {
            return null;
        }
        return Uri.fromFile(f);
    }

    /** Kopie nahraných souborů z minula pryč. */
    private void clearUploads() {
        java.io.File root = new java.io.File(getCacheDir(), "uploads");
        new Thread(() -> deleteTree(root)).start();
    }

    private static void deleteTree(java.io.File f) {
        java.io.File[] kids = f.listFiles();
        if (kids != null) for (java.io.File k : kids) deleteTree(k);
        f.delete();
    }

    // ------------------------------------------------------------------ životní cyklus a uložení panelů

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
    protected void onPause() {
        super.onPause();
        saveSession();
        Tab t = current;
        if (t == null || t.session == null) return;
        if (isInPictureInPictureMode()) return;    // video běží v okénku
        if (t.playing && t.media != null && Prefs.bgAudio(this)) {
            // zvuk na pozadí: panel zůstane aktivní, ovládání v oznámení a na zamčené obrazovce
            bgTab = t;
            MediaService.title = mediaTitle(t);
            MediaService.artist = t.mediaArtist;
            MediaService.controller = new MediaService.Controller() {
                @Override
                public void play() {
                    main.post(() -> {
                        if (t.media != null) t.media.play();
                    });
                }

                @Override
                public void pause() {
                    main.post(() -> {
                        if (t.media != null) t.media.pause();
                    });
                }

                @Override
                public void seekBy(double seconds) {
                    seekTo(MediaService.currentPosition() + seconds);
                }

                @Override
                public void seekTo(double seconds) {
                    main.post(() -> {
                        double max = t.mediaDuration > 0 ? t.mediaDuration : Double.MAX_VALUE;
                        if (t.media != null) t.media.seekTo(Math.max(0, Math.min(max, seconds)), false);
                    });
                }
            };
            MediaService.update(this, true, t.mediaDuration, -1, -1);
            MediaService.start(this);
            return;
        }
        if (t.playing && t.media != null) t.media.pause();
        if (t.session.isOpen()) t.session.setActive(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        MediaService.stop(this);
        MediaService.controller = null;
        bgTab = null;
        Addons.setTop(this);
        if (current != null && current.session != null && current.session.isOpen()) current.session.setActive(true);
        loadPrefs();                         // po návratu z Nastavení
        updateHome();                        // po návratu z Oblíbených
        refreshExtensions();                 // po návratu z Rozšíření
        updateNav();                         // hvězdička po úpravách v Oblíbených
    }

    private static String mediaTitle(Tab t) {
        return t.mediaTitle != null && !t.mediaTitle.isEmpty() ? t.mediaTitle : t.title;
    }

    @Override
    protected void onDestroy() {
        finishLockedFetches(false);
        if (popup != null) popup.dismiss();
        view.releaseSession();
        for (Tab t : tabs) if (t.session != null) t.session.close();
        tabs.clear();
        super.onDestroy();
    }

    /** Panely do souboru (adresa a historie od Gecka); anonymní se neukládají. */
    private void saveSession() {
        JSONArray arr = new JSONArray();
        int cur = 0;
        for (Tab t : tabs) {
            if (t.priv) continue;
            String u = t.url();
            if (u == null || u.isEmpty() || u.startsWith("data:")) u = HOME;
            if (t == current) cur = arr.length();
            JSONObject o = new JSONObject();
            try {
                o.put("url", u);
                if (t.state != null && !isHome(u)) o.put("state", t.state);
            } catch (Exception ignored) {
            }
            arr.put(o);
        }
        JSONObject root = new JSONObject();
        try {
            root.put("current", cur);
            root.put("tabs", arr);
        } catch (Exception ignored) {
        }
        String text = root.toString();
        java.io.File f = new java.io.File(getFilesDir(), "tabs.json");
        new Thread(() -> {
            synchronized (BrowserActivity.class) {
                java.io.File tmp = new java.io.File(f.getPath() + ".tmp");
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                    out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                } catch (Exception e) {
                    return;
                }
                tmp.renameTo(f);
            }
        }).start();
        prefs.edit().remove("tabs").remove("current").apply();
    }

    private void restoreSession() {
        java.io.File f = new java.io.File(getFilesDir(), "tabs.json");
        List<String> urls = new ArrayList<>();
        List<String> states = new ArrayList<>();
        int cur = 0;
        if (f.exists()) {
            try {
                JSONObject root = new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8));
                cur = root.optInt("current");
                JSONArray arr = root.optJSONArray("tabs");
                if (arr != null) for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    urls.add(o.optString("url", HOME));
                    states.add(o.optString("state", null));
                }
            } catch (Exception ignored) {
            }
        } else {
            // starší verze: jen adresy v nastavení
            String saved = prefs.getString("tabs", "");
            if (!saved.isEmpty()) for (String u : saved.split("\n")) {
                urls.add(u);
                states.add(null);
            }
            cur = prefs.getInt("current", 0);
        }
        Tab sel = null;
        for (int i = 0; i < urls.size(); i++) {
            Tab t = newTab(urls.get(i));     // session (a načtení) až při zobrazení
            t.state = states.get(i);
            if (i == cur) sel = t;
        }
        if (sel == null && !tabs.isEmpty()) sel = tabs.get(tabs.size() - 1);
        if (sel != null) switchTo(sel);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
