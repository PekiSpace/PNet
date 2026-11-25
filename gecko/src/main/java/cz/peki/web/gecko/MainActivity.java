package cz.peki.web.gecko;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission;
import org.mozilla.geckoview.GeckoSession.PromptDelegate;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebExtensionController;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pokus: PBrowser nad GeckoView. Jeden viditelný panel (další se skládají na sebe – Zpět je zavírá),
 * adresní řádek dole, vedle něj tlačítka rozšíření a menu.
 *
 * Rozšíření se instalují jako v Firefoxu (podepsané .xpi): uBlock Origin z přibaleného souboru
 * při prvním spuštění, další ze souboru přes menu. Gecko je drží ve svém profilu.
 */
public class MainActivity extends Activity {
    private static final String UBO_ID = "uBlock0@raymondhill.net";
    private static final String UBO_ASSET = "ublock_origin.xpi";
    private static final String SEARCH = "https://duckduckgo.com/?q=";
    private static final int PICK_XPI = 1;

    private GeckoRuntime runtime;
    private WebExtensionController extensions;
    private SharedPreferences prefs;
    private GeckoView view;
    private EditText urlField;
    private ProgressBar progress;
    private View bar;
    private LinearLayout extBar;

    private final List<GeckoSession> stack = new ArrayList<>();
    private final Map<GeckoSession, Boolean> canBack = new HashMap<>();
    private final Map<GeckoSession, String> urls = new HashMap<>();
    private GeckoSession fullScreen;
    private Dialog popup;

    /** Nainstalovaná rozšíření podle id. */
    private final Map<String, WebExtension> installed = new LinkedHashMap<>();
    /** Tlačítka rozšíření v liště (jen ta, která mají browser action). */
    private final Map<String, ExtButton> buttons = new LinkedHashMap<>();
    /** Výchozí stav tlačítka rozšíření a stav pro jednotlivé panely (počítadlo uBO je na panel). */
    private final Map<String, WebExtension.Action> defaultActions = new HashMap<>();
    private final Map<GeckoSession, Map<String, WebExtension.Action>> sessionActions = new HashMap<>();

    /** Instalace přibaleného uBO se potvrzuje sama, rozšíření ze souboru se ptá. */
    private boolean autoAllowInstall;

    private static final class ExtButton {
        FrameLayout root;
        ImageView icon;
        TextView badge;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        runtime = Gecko.runtime(this);
        extensions = runtime.getWebExtensionController();
        prefs = getSharedPreferences("gecko", MODE_PRIVATE);
        buildUi();

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }

        show(newSession());
        loadExtensions();
        if (!handleIntent(getIntent())) {
            urlField.requestFocus();
            urlField.postDelayed(this::showKeyboard, 300);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private boolean handleIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return false;
        Uri data = intent.getData();
        if (data == null) return false;
        current().loadUri(data.toString());
        return true;
    }

    @Override
    protected void onDestroy() {
        if (popup != null) popup.dismiss();
        view.releaseSession();
        for (GeckoSession s : stack) s.close();
        stack.clear();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- rozšíření

    private void loadExtensions() {
        extensions.setPromptDelegate(installPrompt);
        extensions.list().accept(list -> {
            boolean hasUbo = false;
            if (list != null) {
                for (WebExtension e : list) {
                    if (e.isBuiltIn) continue;
                    register(e);
                    if (UBO_ID.equals(e.id)) hasUbo = true;
                }
            }
            // přibalený uBO jen poprvé – když ho pak odebereš, nevrací se
            if (!hasUbo && !prefs.getBoolean("ubo_offered", false)) installBundledUbo();
        }, e -> toast("Seznam rozšíření se nenačetl: " + e.getMessage()));
    }

    private void installBundledUbo() {
        File f = new File(getCacheDir(), UBO_ASSET);
        try (InputStream in = getAssets().open(UBO_ASSET)) {
            copy(in, f);
        } catch (IOException e) {
            toast("Přibalený uBlock Origin chybí: " + e.getMessage());
            return;
        }
        autoAllowInstall = true;
        installFile(f, () -> prefs.edit().putBoolean("ubo_offered", true).apply());
    }

    private void installFile(File f, Runnable onSuccess) {
        extensions.install(Uri.fromFile(f).toString()).accept(ext -> {
            autoAllowInstall = false;
            f.delete();
            if (ext == null) return;
            register(ext);
            if (onSuccess != null) onSuccess.run();
            toast("Nainstalováno: " + name(ext));
        }, e -> {
            autoAllowInstall = false;
            f.delete();
            toast("Rozšíření se nenainstalovalo: " + describe(e));
        });
    }

    private static String describe(Throwable e) {
        if (e instanceof WebExtension.InstallException) {
            int code = ((WebExtension.InstallException) e).code;
            switch (code) {
                case WebExtension.InstallException.ErrorCodes.ERROR_SIGNEDSTATE_REQUIRED:
                    return "není podepsané Mozillou (jde jen .xpi z addons.mozilla.org)";
                case WebExtension.InstallException.ErrorCodes.ERROR_CORRUPT_FILE:
                    return "soubor je poškozený nebo to není .xpi";
                case WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED:
                    return "zrušeno";
                case WebExtension.InstallException.ErrorCodes.ERROR_INCOMPATIBLE:
                    return "nehodí se pro tuhle verzi Gecka";
                default:
                    return "chyba " + code;
            }
        }
        return String.valueOf(e.getMessage());
    }

    /** Dotaz na oprávnění při instalaci. */
    private final WebExtensionController.PromptDelegate installPrompt = new WebExtensionController.PromptDelegate() {
        @Override
        public GeckoResult<WebExtension.PermissionPromptResponse> onInstallPromptRequest(
                WebExtension ext, String[] permissions, String[] origins, String[] dataCollection) {
            if (autoAllowInstall) {
                return GeckoResult.fromValue(new WebExtension.PermissionPromptResponse(true, false, false));
            }
            GeckoResult<WebExtension.PermissionPromptResponse> res = new GeckoResult<>();
            StringBuilder msg = new StringBuilder();
            if (ext.metaData.description != null) msg.append(ext.metaData.description).append("\n\n");
            msg.append("Verze ").append(ext.metaData.version);
            if (permissions.length > 0) msg.append("\n\nOprávnění: ").append(String.join(", ", permissions));
            if (origins.length > 0) msg.append("\n\nWeby: ").append(String.join(", ", origins));
            if (dataCollection.length > 0) msg.append("\n\nSběr dat: ").append(String.join(", ", dataCollection));
            final boolean[] ok = {false};
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Nainstalovat " + name(ext) + "?")
                    .setMessage(msg)
                    .setPositiveButton("Instalovat", (d, w) -> ok[0] = true)
                    .setNegativeButton("Zrušit", null)
                    .setOnDismissListener(x -> res.complete(new WebExtension.PermissionPromptResponse(ok[0], false, false)))
                    .show();
            return res;
        }
    };

    private void register(WebExtension ext) {
        installed.put(ext.id, ext);
        ext.setActionDelegate(actionDelegate);
        ext.setTabDelegate(tabDelegate);
        for (GeckoSession s : stack) attach(s, ext);
    }

    private void unregister(String id) {
        installed.remove(id);
        defaultActions.remove(id);
        for (Map<String, WebExtension.Action> m : sessionActions.values()) m.remove(id);
        ExtButton b = buttons.remove(id);
        if (b != null) extBar.removeView(b.root);
    }

    private void attach(GeckoSession s, WebExtension ext) {
        s.getWebExtensionController().setActionDelegate(ext, actionDelegate);
        s.getWebExtensionController().setTabDelegate(ext, sessionTabDelegate);
    }

    private final WebExtension.ActionDelegate actionDelegate = new WebExtension.ActionDelegate() {
        @Override
        public void onBrowserAction(WebExtension ext, GeckoSession session, WebExtension.Action action) {
            if (session == null) {
                defaultActions.put(ext.id, action);
            } else {
                Map<String, WebExtension.Action> m = sessionActions.get(session);
                if (m == null) sessionActions.put(session, m = new HashMap<>());
                m.put(ext.id, action);
            }
            if (session == null || session == current()) updateButton(ext.id);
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
            GeckoSession s = newSession();
            show(s);
            return GeckoResult.fromValue(s);
        }
    };

    private final WebExtension.SessionTabDelegate sessionTabDelegate = new WebExtension.SessionTabDelegate() {
        @Override
        public GeckoResult<AllowOrDeny> onCloseTab(WebExtension source, GeckoSession session) {
            closeSession(session);
            return GeckoResult.fromValue(AllowOrDeny.ALLOW);
        }

        @Override
        public GeckoResult<AllowOrDeny> onUpdateTab(WebExtension ext, GeckoSession session, WebExtension.UpdateTabDetails details) {
            if (Boolean.TRUE.equals(details.active) && stack.contains(session)) show(session);
            return GeckoResult.fromValue(AllowOrDeny.ALLOW);
        }
    };

    private WebExtension.Action actionFor(String id) {
        Map<String, WebExtension.Action> m = sessionActions.get(current());
        WebExtension.Action a = m != null ? m.get(id) : null;
        WebExtension.Action d = defaultActions.get(id);
        if (a == null) return d;
        return d != null ? a.withDefault(d) : a;
    }

    private void updateAllButtons() {
        for (String id : new ArrayList<>(buttons.keySet())) updateButton(id);
        for (String id : defaultActions.keySet()) if (!buttons.containsKey(id)) updateButton(id);
    }

    private void updateButton(String id) {
        WebExtension.Action a = actionFor(id);
        if (a == null || !installed.containsKey(id)) return;
        ExtButton b = buttons.get(id);
        if (b == null) {
            b = makeButton(id);
            buttons.put(id, b);
            extBar.addView(b.root, new LinearLayout.LayoutParams(dp(44), dp(44)));
        }
        String badge = a.badgeText;
        b.badge.setText(badge == null ? "" : badge);
        b.badge.setVisibility(badge == null || badge.isEmpty() ? View.GONE : View.VISIBLE);
        b.root.setAlpha(Boolean.FALSE.equals(a.enabled) ? 0.4f : 1f);
        if (a.icon != null) {
            final ExtButton bb = b;
            a.icon.getBitmap(dp(48)).accept(bmp -> {
                if (bmp != null) bb.icon.setImageBitmap(bmp);
            }, e -> { });
        }
    }

    private ExtButton makeButton(String id) {
        ExtButton b = new ExtButton();
        b.root = new FrameLayout(this);
        b.root.setPadding(dp(6), dp(6), dp(6), dp(6));
        b.icon = new ImageView(this);
        b.icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.root.addView(b.icon, new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
        b.badge = new TextView(this);
        b.badge.setTextColor(Color.WHITE);
        b.badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        b.badge.setPadding(dp(4), 0, dp(4), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF666666);
        bg.setCornerRadius(dp(8));
        b.badge.setBackground(bg);
        b.badge.setVisibility(View.GONE);
        b.root.addView(b.badge, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END));
        WebExtension ext = installed.get(id);
        b.root.setContentDescription(ext != null ? name(ext) : id);
        b.root.setOnClickListener(v -> clickExtension(id));
        b.root.setOnLongClickListener(v -> {
            WebExtension e = installed.get(id);
            if (e != null) manageExtension(e);
            return true;
        });
        return b;
    }

    private void clickExtension(String id) {
        Map<String, WebExtension.Action> m = sessionActions.get(current());
        WebExtension.Action a = m != null ? m.get(id) : null;
        if (a == null) a = defaultActions.get(id);
        if (a == null) return;
        hideKeyboard();
        a.click();
    }

    /** Vyskakovací okno rozšíření jako panel zdola. */
    private GeckoResult<GeckoSession> openPopup() {
        GeckoSession s = new GeckoSession();
        s.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onCloseRequest(GeckoSession session) {
                if (popup != null) popup.dismiss();
            }
        });
        s.setPromptDelegate(promptDelegate);
        s.open(runtime);

        GeckoView pv = new GeckoView(this);
        pv.setSession(s);

        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(pv);
        Window w = d.getWindow();
        if (w != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFF1C1B1F);
            bg.setCornerRadii(new float[]{dp(20), dp(20), dp(20), dp(20), 0, 0, 0, 0});
            w.setBackgroundDrawable(bg);
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    (int) (getResources().getDisplayMetrics().heightPixels * 0.75f));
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

    // ---------------------------------------------------------------- menu a správa rozšíření

    private void showMenu() {
        hideKeyboard();
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Načíst rozšíření ze souboru…");
        actions.add(this::pickXpi);
        for (WebExtension e : installed.values()) {
            boolean on = e.metaData.enabled;
            labels.add(name(e) + " " + e.metaData.version + (on ? "" : " (vypnuto)"));
            actions.add(() -> manageExtension(e));
        }
        new AlertDialog.Builder(this)
                .setTitle("Rozšíření")
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void manageExtension(WebExtension ext) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        String options = ext.metaData.optionsPageUrl;
        if (options != null && ext.metaData.enabled) {
            labels.add("Nastavení");
            actions.add(() -> {
                GeckoSession s = newSession();
                show(s);
                s.loadUri(options);
            });
        }
        if (ext.metaData.enabled) {
            labels.add("Vypnout");
            actions.add(() -> extensions.disable(ext, WebExtensionController.EnableSource.USER)
                    .accept(this::replaced, e -> toast(describe(e))));
        } else {
            labels.add("Zapnout");
            actions.add(() -> extensions.enable(ext, WebExtensionController.EnableSource.USER)
                    .accept(this::replaced, e -> toast(describe(e))));
        }
        labels.add("Odebrat");
        actions.add(() -> new AlertDialog.Builder(this)
                .setMessage("Odebrat " + name(ext) + " i s jeho nastavením?")
                .setPositiveButton("Odebrat", (d, w) -> extensions.uninstall(ext)
                        .accept(v -> unregister(ext.id), e -> toast(describe(e))))
                .setNegativeButton("Zrušit", null)
                .show());
        new AlertDialog.Builder(this)
                .setTitle(name(ext) + " " + ext.metaData.version)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    /** Po zapnutí/vypnutí vrací Gecko nový objekt rozšíření. */
    private void replaced(WebExtension ext) {
        if (ext == null) return;
        if (ext.metaData.enabled) {
            register(ext);
        } else {
            unregister(ext.id);
            installed.put(ext.id, ext);     // zůstane v menu, jen bez tlačítka
        }
    }

    private void pickXpi() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/x-xpinstall", "application/zip", "application/octet-stream"});
        try {
            startActivityForResult(i, PICK_XPI);
        } catch (Exception e) {
            toast("Není čím vybrat soubor");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_XPI || result != RESULT_OK || data == null || data.getData() == null) return;
        File f = new File(getCacheDir(), "import-" + System.currentTimeMillis() + ".xpi");
        try (InputStream in = getContentResolver().openInputStream(data.getData())) {
            if (in == null) throw new IOException("soubor nejde otevřít");
            copy(in, f);
        } catch (IOException e) {
            toast("Soubor se nenačetl: " + e.getMessage());
            return;
        }
        autoAllowInstall = false;
        installFile(f, null);
    }

    private static void copy(InputStream in, File to) throws IOException {
        try (OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static String name(WebExtension e) {
        return e.metaData.name != null ? e.metaData.name : e.id;
    }

    // ---------------------------------------------------------------- panely

    private GeckoSession current() {
        return stack.isEmpty() ? null : stack.get(stack.size() - 1);
    }

    private GeckoSession newSession() {
        GeckoSession s = new GeckoSession(new GeckoSessionSettings.Builder()
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .build());
        s.setNavigationDelegate(navigationDelegate);
        s.setProgressDelegate(progressDelegate);
        s.setContentDelegate(contentDelegate);
        s.setPromptDelegate(promptDelegate);
        s.open(runtime);
        for (WebExtension e : installed.values()) if (e.metaData.enabled) attach(s, e);
        return s;
    }

    /** Ukáže panel (a dá ho navrch zásobníku). */
    private void show(GeckoSession s) {
        GeckoSession prev = current();
        if (prev != null && prev != s) {
            prev.setActive(false);
            extensions.setTabActive(prev, false);
        }
        stack.remove(s);
        stack.add(s);
        view.releaseSession();
        view.setSession(s);
        s.setActive(true);
        extensions.setTabActive(s, true);
        String u = urls.get(s);
        if (!urlField.hasFocus()) urlField.setText(u == null || "about:blank".equals(u) ? "" : u);
        progress.setVisibility(View.GONE);
        updateAllButtons();
    }

    private void closeSession(GeckoSession s) {
        boolean wasCurrent = s == current();
        stack.remove(s);
        canBack.remove(s);
        urls.remove(s);
        sessionActions.remove(s);
        if (wasCurrent) view.releaseSession();
        s.close();
        if (stack.isEmpty()) {
            show(newSession());
        } else if (wasCurrent) {
            show(current());
        }
    }

    private void handleBack() {
        if (popup != null) {
            popup.dismiss();
            return;
        }
        GeckoSession s = current();
        if (s == null) {
            finish();
            return;
        }
        if (fullScreen != null) {
            fullScreen.exitFullScreen();
            return;
        }
        if (urlField.hasFocus()) {
            urlField.clearFocus();
            hideKeyboard();
            return;
        }
        if (Boolean.TRUE.equals(canBack.get(s))) {
            s.goBack();
        } else if (stack.size() > 1) {
            closeSession(s);
        } else {
            moveTaskToBack(true);
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        handleBack();
    }

    // ---------------------------------------------------------------- delegáti stránky

    private final GeckoSession.NavigationDelegate navigationDelegate = new GeckoSession.NavigationDelegate() {
        // novější GeckoView má navíc hasUserGesture; obě podoby bez @Override, ať to sedí na každou verzi
        public void onLocationChange(GeckoSession session, String url, List<ContentPermission> perms, Boolean hasUserGesture) {
            locationChanged(session, url);
        }

        public void onLocationChange(GeckoSession session, String url, List<ContentPermission> perms) {
            locationChanged(session, url);
        }

        @Override
        public void onCanGoBack(GeckoSession session, boolean can) {
            canBack.put(session, can);
        }

        /** target=_blank a window.open: nový panel navrch, Zpět ho zavře. */
        @Override
        public GeckoResult<GeckoSession> onNewSession(GeckoSession session, String uri) {
            GeckoSession s = newSession();
            show(s);
            return GeckoResult.fromValue(s);
        }
    };

    private void locationChanged(GeckoSession session, String url) {
        urls.put(session, url);
        if (session == current() && !urlField.hasFocus()) {
            urlField.setText(url == null || "about:blank".equals(url) ? "" : url);
        }
    }

    private final GeckoSession.ProgressDelegate progressDelegate = new GeckoSession.ProgressDelegate() {
        @Override
        public void onProgressChange(GeckoSession session, int p) {
            if (session != current()) return;
            progress.setProgress(p);
            progress.setVisibility(p > 0 && p < 100 ? View.VISIBLE : View.GONE);
        }
    };

    private final GeckoSession.ContentDelegate contentDelegate = new GeckoSession.ContentDelegate() {
        @Override
        public void onCloseRequest(GeckoSession session) {
            closeSession(session);
        }

        @Override
        public void onFullScreen(GeckoSession session, boolean full) {
            fullScreen = full ? session : null;
            bar.setVisibility(full ? View.GONE : View.VISIBLE);
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = getWindow().getInsetsController();
                if (c == null) return;
                if (full) {
                    c.hide(WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                } else {
                    c.show(WindowInsets.Type.systemBars());
                }
            } else {
                if (full) getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            }
        }
    };

    /** Základní dialogy: alert, confirm, výběr ze seznamu (select). */
    private final PromptDelegate promptDelegate = new PromptDelegate() {
        @Override
        public GeckoResult<PromptResponse> onAlertPrompt(GeckoSession session, PromptDelegate.AlertPrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(prompt.title)
                    .setMessage(prompt.message)
                    .setPositiveButton("OK", null)
                    .setOnDismissListener(x -> res.complete(prompt.dismiss()))
                    .show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onButtonPrompt(GeckoSession session, PromptDelegate.ButtonPrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            final PromptResponse[] answer = {null};
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(prompt.title)
                    .setMessage(prompt.message)
                    .setPositiveButton("OK", (d, w) -> answer[0] = prompt.confirm(PromptDelegate.ButtonPrompt.Type.POSITIVE))
                    .setNegativeButton("Zrušit", (d, w) -> answer[0] = prompt.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE))
                    .setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.dismiss()))
                    .show();
            return res;
        }

        @Override
        public GeckoResult<PromptResponse> onChoicePrompt(GeckoSession session, PromptDelegate.ChoicePrompt prompt) {
            GeckoResult<PromptResponse> res = new GeckoResult<>();
            List<PromptDelegate.ChoicePrompt.Choice> flat = new ArrayList<>();
            flatten(prompt.choices, flat);
            if (prompt.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE || flat.isEmpty()) {
                res.complete(prompt.dismiss());     // vícenásobný výběr zatím ne
                return res;
            }
            String[] labels = new String[flat.size()];
            int checked = -1;
            for (int i = 0; i < flat.size(); i++) {
                labels[i] = flat.get(i).label;
                if (flat.get(i).selected) checked = i;
            }
            final PromptResponse[] answer = {null};
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(prompt.title)
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        answer[0] = prompt.confirm(flat.get(which));
                        d.dismiss();
                    })
                    .setOnDismissListener(x -> res.complete(answer[0] != null ? answer[0] : prompt.dismiss()))
                    .show();
            return res;
        }

        private void flatten(PromptDelegate.ChoicePrompt.Choice[] in, List<PromptDelegate.ChoicePrompt.Choice> out) {
            if (in == null) return;
            for (PromptDelegate.ChoicePrompt.Choice c : in) {
                if (c.items != null) flatten(c.items, out);
                else if (!c.separator && !c.disabled) out.add(c);
            }
        }
    };

    // ---------------------------------------------------------------- UI

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF1C1B1F);

        view = new GeckoView(this);
        root.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(6), dp(4), dp(6));
        bar = row;

        urlField = new EditText(this);
        urlField.setSingleLine(true);
        urlField.setHint("Hledat nebo zadat adresu");
        urlField.setTextColor(Color.WHITE);
        urlField.setHintTextColor(0x99FFFFFF);
        urlField.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        urlField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlField.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        urlField.setSelectAllOnFocus(true);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(0xFF2B2930);
        pill.setCornerRadius(dp(22));
        urlField.setBackground(pill);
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
            if (!has) {
                String u = urls.get(current());
                urlField.setText(u == null || "about:blank".equals(u) ? "" : u);
            }
        });
        row.addView(urlField, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // tlačítka rozšíření (klepnutí = jejich okno, podržení = správa)
        extBar = new LinearLayout(this);
        extBar.setOrientation(LinearLayout.HORIZONTAL);
        extBar.setPadding(dp(4), 0, 0, 0);
        row.addView(extBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView menu = new TextView(this);
        menu.setText("⋮");
        menu.setTextColor(Color.WHITE);
        menu.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        menu.setGravity(Gravity.CENTER);
        menu.setContentDescription("Menu");
        menu.setOnClickListener(v -> showMenu());
        row.addView(menu, new LinearLayout.LayoutParams(dp(40), dp(44)));

        root.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // od Androidu 15 je okno přes celou obrazovku – odsadit od systémových lišt a klávesnice
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        setContentView(root);
    }

    private void go(String text) {
        String t = text.trim();
        if (t.isEmpty()) return;
        String url;
        if (t.matches("(?i)^(https?|about|file|moz-extension|resource):.*")) {
            url = t;
        } else if (!t.contains(" ") && t.contains(".")) {
            url = "https://" + t;
        } else {
            url = SEARCH + Uri.encode(t);
        }
        urlField.clearFocus();
        hideKeyboard();
        current().loadUri(url);
        view.requestFocus();
    }

    private void showKeyboard() {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.showSoftInput(urlField, InputMethodManager.SHOW_IMPLICIT);
    }

    private void hideKeyboard() {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(urlField.getWindowToken(), 0);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
