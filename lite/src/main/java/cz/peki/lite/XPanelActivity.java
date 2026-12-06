package cz.peki.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Ovládací panel pro X – nastavení (vzhled jako Nastavení PNet Lite). */
public class XPanelActivity extends Activity {
    private LinearLayout col;
    private EditText muted, css;
    private final List<View> dependent = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.RAL7015);
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(24));
        scroll.addView(col);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, 0, 0, dp(12));
        TextView back = Ui.text(this, "‹", 30, Ui.TEXT);
        back.setGravity(Gravity.CENTER);
        back.setBackground(Ui.edged(this, Ui.RAL7021, dp(22)));
        back.setOnClickListener(v -> finish());
        head.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView title = Ui.text(this, "Ovládací panel pro X", 24, Ui.TEXT);
        title.setPadding(dp(14), 0, 0, 0);
        head.addView(title);
        col.addView(head);

        LinearLayout c = card("Panel");
        toggle(c, "Zapnout ovládací panel pro X", XPanel.enabled(this), v -> {
            XPanel.setEnabled(this, v);
            refreshEnabled();
        });
        note(c, "Úpravy webu x.com přímo v PNet Lite. Reklamy, doporučení, reposty a ztlumené příspěvky se vyřadí už z dat, "
                + "takže je X vůbec nevykreslí a nezůstane po nich místo. Vše běží jen v telefonu, nic se nikam neposílá. "
                + "Změny platí po návratu do prohlížeče – otevřený X se sám obnoví.");

        c = null;
        for (Object[] t : XPanel.TOGGLES) {
            if (t[0] == null) {
                c = card((String) t[1]);
                dependent.add(c);
                continue;
            }
            String key = (String) t[0];
            toggle(c, (String) t[1], XPanel.get(this, key), v -> XPanel.set(this, key, v));
            if ("hidePremiumReplies".equals(key)) {
                note(c, "Odpovědi lidí, které sleduješ, a autora příspěvku zůstanou vidět.");
            }
            if ("defaultFollowing".equals(key)) {
                note(c, "Po otevření domovské stránky se přepne na Sledované. Pro vás jde dál otevřít ručně.");
            }
        }

        c = card("Ztlumená slova");
        dependent.add(c);
        muted = field(c, XPanel.text(this, XPanel.MUTED), "jedno slovo nebo fráze na řádek", 4);
        note(c, "Příspěvky, které obsahují některé z nich (i v repostu nebo ve jménu @účtu), se v časové ose ani v odpovědích neukážou. "
                + "Hledají se celá slova bez ohledu na velikost písmen. Regulární výraz napiš mezi lomítka, např. /krypto\\w*/.");

        c = card("Vlastní CSS");
        dependent.add(c);
        css = field(c, XPanel.text(this, XPanel.CSS), "např. [data-testid=\"sidebarColumn\"] { display: none }", 5);
        css.setTypeface(Typeface.MONOSPACE);
        note(c, "Vlastní styly pro x.com – přidají se za styly panelu.");

        c = card("Výchozí nastavení");
        dependent.add(c);
        button(c, "Vrátit vše na výchozí", () -> new AlertDialog.Builder(this)
                .setTitle("Vrátit výchozí nastavení?")
                .setMessage("Přepínače, ztlumená slova i vlastní CSS se vrátí do původního stavu.")
                .setPositiveButton("Vrátit", (d, w) -> {
                    XPanel.reset(this);
                    recreate();
                })
                .setNegativeButton("Zrušit", null)
                .show());

        refreshEnabled();
        setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            scroll.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        } else {
            getWindow().setStatusBarColor(Ui.RAL7015);
            getWindow().setNavigationBarColor(Ui.RAL7015);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        XPanel.setText(this, XPanel.MUTED, muted.getText().toString());
        XPanel.setText(this, XPanel.CSS, css.getText().toString());
    }

    private void refreshEnabled() {
        boolean on = XPanel.enabled(this);
        for (View v : dependent) v.setAlpha(on ? 1f : 0.45f);
    }

    // ------------------------------------------------------------------ stavební kameny

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private LinearLayout card(String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.edged(this, Ui.RAL7021, dp(20)));
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(16);
        col.addView(c, lp);
        TextView t = Ui.text(this, title, 17, Ui.TEXT);
        t.setPadding(0, 0, 0, dp(8));
        c.addView(t);
        return c;
    }

    private void note(LinearLayout c, String s) {
        TextView t = Ui.text(this, s, 13, Ui.TEXT_DIM);
        t.setPadding(0, dp(2), 0, dp(6));
        c.addView(t);
    }

    interface OnBool {
        void set(boolean v);
    }

    @SuppressWarnings("UseSwitchCompatOrMaterialCode")
    private Switch toggle(LinearLayout c, String text, boolean on, OnBool cb) {
        Switch sw = new Switch(this);
        sw.setText(text);
        sw.setTextSize(15);
        sw.setTextColor(Ui.TEXT);
        sw.setChecked(on);
        sw.setPadding(0, dp(8), 0, dp(8));
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states, new int[]{Ui.TEXT, Ui.SWITCH_OFF_THUMB}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{0xFF9EA3A8, Ui.SWITCH_OFF_TRACK}));
        sw.setOnCheckedChangeListener((b, v) -> {
            if (cb != null) cb.set(v);
        });
        c.addView(sw);
        return sw;
    }

    private EditText field(LinearLayout c, String value, String hint, int lines) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setHint(hint);
        e.setTextSize(14);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.TEXT_DIM);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setMinLines(lines);
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setBackground(Ui.edged(this, Ui.RAL7015, dp(14)));
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(4);
        c.addView(e, lp);
        return e;
    }

    private void button(LinearLayout c, String text, Runnable r) {
        TextView b = Ui.text(this, text, 15, Ui.TEXT);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setBackground(Ui.edged(this, Ui.RAL7015, dp(14)));
        b.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(46));
        lp.topMargin = dp(8);
        c.addView(b, lp);
    }
}
