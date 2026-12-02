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
        boolean desktop, external, fromHome;
        Tab parent;
        ScriptHandler xads;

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
    private ImageView navBack, navForward, navReload, navStar, barButton;

    private String barMode = "auto";
    private boolean barHidden, imeUp, mediaView, fullScreen;
    private int scrollAcc;
    private View customView;
    private WebChromeClient.CustomViewCallback customCallback;
    private ValueCallback<Uri[]> fileCallback;
    private Dialog popup;
    private String xadsScript;

    // ------------------------------------------------------------------ start

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        WebView.setWebContentsDebuggingEnabled(false);
        buildUi();
        loadPrefs();
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }
        if (!handleIntent(getIntent())) switchTo(newTab(HOME));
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
        for (Tab t : tabs) if (t.web != null && t != current) t.web.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onDestroy() {
        for (Tab t : tabs) if (t.web != null) t.web.destroy();
        super.onDestroy();
    }

    private void loadPrefs() {
        barMode = Prefs.barMode(this);
        if ("fixed".equals(barMode)) showBar();
        CookieManager.getInstance().setAcceptCookie(true);
        for (Tab t : tabs) applySettings(t);
        updateBarButton();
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

        // spodní lišta pluje nad stránkou a zajíždí celá najednou
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        frame.addView(bottomBar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        suggestBox = new LinearLayout(this);
        suggestBox.setOrientation(LinearLayout.VERTICAL);
        suggestBox.setBackground(Ui.edged(this, Ui.RAL7021, dp(18)));
        suggestBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(dp(8), 0, dp(8), dp(4));
        bottomBar.addView(suggestBox, slp);

        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        toolbar.setPadding(dp(8), dp(6), dp(8), dp(8));
        bottomBar.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout unit = new LinearLayout(this);
        unit.setOrientation(LinearLayout.VERTICAL);
        unit.setBackground(Ui.edged(this, Ui.RAL7021, dp(26)));
        unit.setPadding(dp(6), dp(6), dp(6), dp(2));
        toolbar.addView(unit, new LinearLayout.LayoutParams(-1, -2));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(Ui.TEXT));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x00000000));
        progress.setVisibility(View.GONE);
        unit.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));

        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        urlRow.setPadding(0, 0, dp(6), 0);
        unit.addView(urlRow, new LinearLayout.LayoutParams(-1, -2));

        urlField = new EditText(this);
        urlField.setSingleLine(true);
        urlField.setTextSize(15);
        urlField.setTextColor(Ui.TEXT);
        urlField.setHintTextColor(Ui.TEXT_DIM);
        urlField.setHint("Hledat nebo zadat adresu");
        urlField.setSelectAllOnFocus(true);
        urlField.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        urlField.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        GradientDrawable ub = Ui.round(0xFF24272A, dp(20));
        ub.setStroke(Math.max(1, dp(1)), Ui.FRAME_DIM);
        urlField.setBackground(ub);
        urlField.setPadding(dp(16), dp(10), dp(16), dp(10));
        urlField.setOnEditorActionListener((v, id, ev) -> {
            go(urlField.getText().toString());
            return true;
        });
        urlField.setOnFocusChangeListener((v, has) -> {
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
        urlRow.addView(urlField, new LinearLayout.LayoutParams(0, -2, 1f));

        tabsCount = Ui.text(this, "1", 14, Ui.TEXT);
        tabsCount.setGravity(Gravity.CENTER);
        GradientDrawable tc = Ui.round(0x00000000, dp(7));
        tc.setStroke(dp(2), Ui.TEXT);
        tabsCount.setBackground(tc);
        tabsCount.setOnClickListener(v -> showTabs());
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(28), dp(28));
        tlp.setMargins(dp(14), 0, dp(10), 0);
        urlRow.addView(tabsCount, tlp);

        ImageView menu = new ImageView(this);
        menu.setImageResource(R.drawable.ic_more_vert);
        menu.setColorFilter(Ui.TEXT);
        menu.setPadding(dp(8), dp(8), dp(8), dp(8));
        menu.setOnClickListener(v -> showMenu());
        urlRow.addView(menu, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout tools = new LinearLayout(this);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(dp(4), dp(2), dp(4), 0);
        unit.addView(tools, new LinearLayout.LayoutParams(-1, dp(50)));
        navBack = tool(tools, R.drawable.ic_arrow_back, v -> handleBack());
        navForward = tool(tools, R.drawable.ic_arrow_forward, v -> {
            if (current != null && current.web.canGoForward()) current.web.goForward();
        });
        navReload = tool(tools, R.drawable.ic_refresh, v -> {
            if (current == null || current.home()) return;
            if (current.progress < 100) current.web.stopLoading();
            else current.web.reload();
        });
        navStar = tool(tools, R.drawable.ic_star, v -> {
            if (current == null || current.home()) return;
            Store.get(this).toggleFav(current.title, current.url);
            updateNav();
            toast(Store.get(this).isFav(current.url) ? "Přidáno do Rychlého přístupu" : "Odebráno z Rychlého přístupu");
        });
        tool(tools, R.drawable.ic_close, v -> closeTab(current));
        tool(tools, R.drawable.ic_note_add, v -> switchTo(newTab(HOME)));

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
            int h = b - t;
            if (homeView.getPaddingBottom() != h) homeView.post(() -> homeView.setPadding(0, 0, 0, h));
        });

        // vyvolání schované lišty (režim „Tlačítkem“)
        barButton = new ImageView(this);
        barButton.setImageResource(R.drawable.ic_arrow_back);
        barButton.setRotation(90);
        barButton.setColorFilter(Ui.TEXT);
        barButton.setPadding(dp(11), dp(11), dp(11), dp(11));
        GradientDrawable bb = Ui.round(0x592E3234, dp(22));
        bb.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        barButton.setBackground(bb);
        barButton.setVisibility(View.GONE);
        barButton.setOnClickListener(v -> showBar());
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM | Gravity.END);
        blp.setMargins(0, 0, dp(16), dp(16));
        frame.addView(barButton, blp);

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
                FrameLayout.LayoutParams bl = (FrameLayout.LayoutParams) barButton.getLayoutParams();
                bl.bottomMargin = dp(16) + i.bottom;
                barButton.setLayoutParams(bl);
                // s klávesnicí se stránka zkrátí nad ni
                int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
                FrameLayout.LayoutParams wl = (FrameLayout.LayoutParams) webHolder.getLayoutParams();
                if (wl.bottomMargin != ime) {
                    wl.bottomMargin = ime;
                    webHolder.setLayoutParams(wl);
                }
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

    private ImageView tool(LinearLayout row, int icon, View.OnClickListener l) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.TEXT);
        iv.setPadding(0, dp(12), 0, dp(12));
        iv.setOnClickListener(l);
        row.addView(iv, new LinearLayout.LayoutParams(0, -1, 1f));
        return iv;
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
            current.web.onPause();
            webHolder.removeView(current.web);
        }
        current = t;
        if (t.web.getParent() == null) webHolder.addView(t.web, 0, new FrameLayout.LayoutParams(-1, -1));
        t.web.onResume();
        closeFind();
        mediaView = isMediaUrl(t.url);
        applyBarVisibility();
        barHidden = true;
        showBar();
        showUrl();
        updateHome();
        updateNav();
        tabsCount.setText(String.valueOf(tabs.size()));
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

    @SuppressLint("SetJavaScriptEnabled")
    private WebView makeWeb(Tab t) {
        WebView w = new WebView(this);
        w.setBackgroundColor(0xFFFFFFFF);
        applySettings(t, w);
        w.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            if (t == current) onPageScroll(y, y - oy);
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
                if (t.xads == null && Prefs.xads(MainActivity.this) && isX(url)) view.evaluateJavascript(xads(), null);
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
                return AdBlock.get(MainActivity.this).check(req.getUrl(), page);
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
                req.deny();     // kamera / mikrofon: aplikace na ně nemá oprávnění
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                cb.invoke(origin, false, false);
            }
        });
        if (Prefs.xads(this) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                t.xads = WebViewCompat.addDocumentStartJavaScript(w, xads(), X_ORIGINS);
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
        s.setTextZoom(Prefs.textZoom(this));
        s.setUserAgentString(t.desktop ? DESKTOP_UA : null);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, Prefs.thirdCookies(this));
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
        if (req == REQ_FILE && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCallback = null;
        }
    }

    // ------------------------------------------------------------------ lišta

    private void onPageScroll(int y, int dy) {
        if ("fixed".equals(barMode)) return;
        if ((urlField.hasFocus() && imeUp) || findBar.getVisibility() == View.VISIBLE || fullScreen) return;
        if ("button".equals(barMode)) {
            scrollAcc += Math.abs(dy);
            if (scrollAcc > dp(24)) {
                scrollAcc = 0;
                hideBar();
            }
            return;
        }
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
        bottomBar.animate().cancel();
        bottomBar.animate().translationY(bottomBar.getHeight()).setDuration(180);
        updateBarButton();
    }

    private void showBar() {
        if (!barHidden) return;
        barHidden = false;
        bottomBar.animate().cancel();
        bottomBar.animate().translationY(0).setDuration(180);
        updateBarButton();
    }

    /** Lišta úplně pryč: video přes celou obrazovku, fotka/video na X, psaní do stránky. */
    private void applyBarVisibility() {
        boolean typing = imeUp && !urlField.hasFocus() && findBar.getVisibility() != View.VISIBLE;
        boolean gone = fullScreen || typing || (mediaView && !urlField.hasFocus() && findBar.getVisibility() != View.VISIBLE);
        bottomBar.setVisibility(gone ? View.GONE : View.VISIBLE);
        updateBarButton();
    }

    private void updateBarButton() {
        if (barButton == null) return;
        boolean show = "button".equals(barMode) && barHidden && bottomBar.getVisibility() == View.VISIBLE && !fullScreen;
        barButton.setVisibility(show ? View.VISIBLE : View.GONE);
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
        urlField.setText(current.home() ? "" : displayUrl(current.url));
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
        navForward.setAlpha(current.web.canGoForward() ? 1f : 0.35f);
        navReload.setImageResource(current.progress < 100 && !current.home() ? R.drawable.ic_close : R.drawable.ic_refresh);
        boolean fav = !current.home() && Store.get(this).isFav(current.url);
        navStar.setImageResource(fav ? R.drawable.ic_star_fill : R.drawable.ic_star);
        navStar.setAlpha(current.home() ? 0.35f : 1f);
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
        d.setOnDismissListener(x -> popup = null);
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

    private void row(LinearLayout parent, int icon, String text, Runnable r) {
        row(parent, icon, text, r, -1);
    }

    private void row(LinearLayout parent, int icon, String text, Runnable r, int width) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.TEXT);
        row.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView tv = Ui.text(this, text, 15, Ui.TEXT);
        tv.setPadding(dp(16), 0, 0, 0);
        row.addView(tv);
        row.setOnClickListener(v -> {
            if (popup != null) popup.dismiss();
            r.run();
        });
        parent.addView(row, new LinearLayout.LayoutParams(width, -2));
    }

    private void showMenu() {
        boolean page = current != null && !current.home();
        LinearLayout card = card();
        if (page) {
            TextView host = Ui.line(this, displayUrl(current.url), 13, Ui.TEXT_DIM);
            host.setGravity(Gravity.CENTER);
            host.setPadding(dp(14), dp(6), dp(14), dp(6));
            card.addView(host);
        }
        // seznam funkcí uprostřed, názvy zarovnané podle ikon
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(c, clp);
        if (page) row(c, R.drawable.ic_print, "Uložit jako PDF", this::printPdf);
        if (page) row(c, R.drawable.ic_search, "Najít na stránce", this::openFind);
        if (page) row(c, R.drawable.ic_share, "Sdílet", () -> share(current.url));
        if (page) row(c, R.drawable.ic_public, current.desktop ? "Verze pro mobil" : "Verze pro počítač", () -> {
            current.desktop = !current.desktop;
            applySettings(current);
            current.web.reload();
        });
        if (page) row(c, R.drawable.ic_add_to_home_screen, "Přidat na plochu", () -> addToHome(current));
        if (page) row(c, R.drawable.ic_translate, isTranslated(current.url) ? "Původní stránka" : "Přeložit stránku (Google)",
                () -> translate(current));
        row(c, R.drawable.ic_history, "Historie", this::showHistory);
        row(c, R.drawable.ic_download, "Stahování", () -> {
            try {
                startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
            } catch (Exception e) {
                toast("Správce stahování není k dispozici");
            }
        });
        row(c, R.drawable.ic_settings, "Nastavení", () -> startActivity(new Intent(this, SettingsActivity.class)));
        sheet(card);
    }

    private void showTabs() {
        LinearLayout c = card();
        for (Tab t : new ArrayList<>(tabs)) {
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(14), dp(8), dp(4), dp(8));
            if (t == current) r.setBackground(Ui.round(Ui.TILE, dp(16)));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(Ui.line(this, t.home() ? "Úvodní stránka" : (t.title.isEmpty() ? displayUrl(t.url) : t.title), 14, Ui.TEXT));
            if (!t.home()) texts.addView(Ui.line(this, displayUrl(t.url), 12, Ui.TEXT_DIM));
            r.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            r.addView(Ui.iconButton(this, "✕", v -> {
                closeTab(t);
                if (popup != null) popup.dismiss();
                if (tabs.size() > 1) showTabs();
            }));
            r.setOnClickListener(v -> {
                if (popup != null) popup.dismiss();
                switchTo(t);
            });
            c.addView(r);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(c);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(sv, new LinearLayout.LayoutParams(-1, -2, 1f));
        LinearLayout btns = new LinearLayout(this);
        btns.setPadding(0, dp(10), 0, 0);
        btns.addView(button("Nový panel", () -> switchTo(newTab(HOME))), new LinearLayout.LayoutParams(0, dp(46), 1f));
        View gap = new View(this);
        btns.addView(gap, new LinearLayout.LayoutParams(dp(10), 1));
        btns.addView(button("Zavřít vše", () -> {
            for (Tab t : new ArrayList<>(tabs)) {
                tabs.remove(t);
                webHolder.removeView(t.web);
                t.web.destroy();
            }
            current = null;
            switchTo(newTab(HOME));
        }), new LinearLayout.LayoutParams(0, dp(46), 1f));
        box.addView(btns);
        Dialog d = sheet(box);
        Window w = d.getWindow();
        if (w != null && tabs.size() > 6) w.setLayout(-1, (int) (getResources().getDisplayMetrics().heightPixels * 0.7));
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
        toolbar.setVisibility(View.GONE);
        hideSuggestions();
        findBar.setVisibility(View.VISIBLE);
        findField.setText("");
        findCount.setText("");
        current.web.setFindListener((active, total, done) -> {
            if (done) findCount.setText(total == 0 ? "0/0" : (active + 1) + "/" + total);
        });
        findField.requestFocus();
        findField.post(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.showSoftInput(findField, InputMethodManager.SHOW_IMPLICIT);
        });
        applyBarVisibility();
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
