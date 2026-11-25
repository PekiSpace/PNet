package cz.peki.web.gecko;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pokus: PBrowser nad GeckoView. Jeden viditelný panel (další se skládají na sebe – Zpět je zavírá),
 * adresní řádek dole a tlačítko uBlock Origin s počítadlem zablokovaných požadavků.
 */
public class MainActivity extends Activity {
    private static final String UBO_ID = "uBlock0@raymondhill.net";
    private static final String UBO_URI = "resource://android/assets/ubo/";
    private static final String SEARCH = "https://duckduckgo.com/?q=";

    private GeckoRuntime runtime;
    private GeckoView view;
    private EditText urlField;
    private ProgressBar progress;
    private View bar;
    private ImageView uboIcon;
    private TextView uboBadge;

    private final List<GeckoSession> stack = new ArrayList<>();
    private final Map<GeckoSession, Boolean> canBack = new HashMap<>();
    private final Map<GeckoSession, String> urls = new HashMap<>();
    private final Map<GeckoSession, WebExtension.Action> actions = new HashMap<>();
    private GeckoSession fullScreen;

    private WebExtension ubo;
    private WebExtension.Action uboDefault;
    private Dialog popup;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        runtime = Gecko.runtime(this);
        buildUi();

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }

        loadUbo();
        show(newSession());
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

    // ---------------------------------------------------------------- uBlock Origin

    private void loadUbo() {
        runtime.getWebExtensionController().ensureBuiltIn(UBO_URI, UBO_ID).accept(ext -> {
            ubo = ext;
            ext.setActionDelegate(actionDelegate);
            ext.setTabDelegate(tabDelegate);
            for (GeckoSession s : stack) attachUbo(s);
        }, e -> toast("uBlock Origin se nenačetl: " + e));
    }

    private void attachUbo(GeckoSession s) {
        if (ubo == null) return;
        s.getWebExtensionController().setActionDelegate(ubo, actionDelegate);
        s.getWebExtensionController().setTabDelegate(ubo, sessionTabDelegate);
    }

    private final WebExtension.ActionDelegate actionDelegate = new WebExtension.ActionDelegate() {
        @Override
        public void onBrowserAction(WebExtension ext, GeckoSession session, WebExtension.Action action) {
            if (session == null) uboDefault = action;
            else actions.put(session, action);
            updateUboButton();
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

    private WebExtension.Action currentAction() {
        WebExtension.Action a = actions.get(current());
        if (a == null) return uboDefault;
        return uboDefault != null ? a.withDefault(uboDefault) : a;
    }

    private void updateUboButton() {
        WebExtension.Action a = currentAction();
        if (a == null) return;
        String badge = a.badgeText;
        uboBadge.setText(badge == null ? "" : badge);
        uboBadge.setVisibility(badge == null || badge.isEmpty() ? View.GONE : View.VISIBLE);
        if (a.icon != null) {
            a.icon.getBitmap(dp(48)).accept(bmp -> {
                if (bmp != null) uboIcon.setImageBitmap(bmp);
            }, e -> { });
        }
    }

    private void clickUbo() {
        WebExtension.Action a = actions.get(current());
        if (a == null) a = uboDefault;
        if (a == null) {
            toast("uBlock Origin se ještě načítá");
            return;
        }
        hideKeyboard();
        a.click();
    }

    /** Vyskakovací okno uBO jako panel zdola. */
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
        attachUbo(s);
        return s;
    }

    /** Ukáže panel (a dá ho navrch zásobníku). */
    private void show(GeckoSession s) {
        GeckoSession prev = current();
        if (prev != null && prev != s) {
            prev.setActive(false);
            runtime.getWebExtensionController().setTabActive(prev, false);
        }
        stack.remove(s);
        stack.add(s);
        view.releaseSession();
        view.setSession(s);
        s.setActive(true);
        runtime.getWebExtensionController().setTabActive(s, true);
        String u = urls.get(s);
        if (!urlField.hasFocus()) urlField.setText(u == null || "about:blank".equals(u) ? "" : u);
        progress.setVisibility(View.GONE);
        updateUboButton();
    }

    private void closeSession(GeckoSession s) {
        boolean wasCurrent = s == current();
        stack.remove(s);
        canBack.remove(s);
        urls.remove(s);
        actions.remove(s);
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
        row.setPadding(dp(10), dp(6), dp(6), dp(6));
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

        // tlačítko uBO: ikona a počet zablokovaných na stránce
        FrameLayout ub = new FrameLayout(this);
        ub.setPadding(dp(8), dp(4), dp(8), dp(4));
        uboIcon = new ImageView(this);
        uboIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ub.addView(uboIcon, new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
        uboBadge = new TextView(this);
        uboBadge.setTextColor(Color.WHITE);
        uboBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        uboBadge.setPadding(dp(4), 0, dp(4), 0);
        GradientDrawable bb = new GradientDrawable();
        bb.setColor(0xFF666666);
        bb.setCornerRadius(dp(8));
        uboBadge.setBackground(bb);
        uboBadge.setVisibility(View.GONE);
        ub.addView(uboBadge, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END));
        ub.setOnClickListener(v -> clickUbo());
        ub.setContentDescription("uBlock Origin");
        row.addView(ub, new LinearLayout.LayoutParams(dp(52), dp(44)));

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
