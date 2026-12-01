package cz.peki.web;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.TextView;

/** Společné barvy a pomocníci pro UI skládané v kódu (stejný styl jako Pekey). */
final class Ui {
    // barvy jako v nastavení Pekey: černá, bílá, modrá
    static final int BG = 0xFF000000;
    static final int CARD = 0xFF101114;
    static final int CARD_HI = 0xFF1E2026;     // „surface“ – tlačítka, čipy, oddělovače
    static final int TEXT = 0xFFFFFFFF;
    static final int TEXT_DIM = 0xFF8E9099;
    static final int ACCENT = 0xFF2D7BFF;
    static final int ACCENT_LIGHT = 0xFF7DB0FF;
    static final int WARN = 0xFFFF8A65;
    static final int SWITCH_OFF_THUMB = 0xFFB8BAC2;
    static final int SWITCH_OFF_TRACK = 0xFF3A3D45;
    // šedé odstíny RAL (lišta, nastavení) a tenký bílý rámeček
    static final int RAL7021 = 0xFF2E3234;     // černošedá
    static final int RAL7015 = 0xFF4D5258;     // břidlicově šedá
    static final int FRAME = 0xE6FFFFFF;
    static final int FRAME_DIM = 0x40FFFFFF;
    static final int EDGE = 0xFF1A1C1E;        // jemný tmavší okraj
    static final int TILE = 0xFF3A3E41;        // dlaždice / tlačítka uvnitř boxu RAL 7021

    private Ui() {
    }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static TextView text(Context c, String s, int sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    static TextView line(Context c, String s, int sp, int color) {
        TextView t = text(c, s, sp, color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    /** Plocha s tenkým bílým rámečkem. */
    static GradientDrawable framed(Context c, int color, float radiusPx) {
        GradientDrawable d = round(color, radiusPx);
        d.setStroke(Math.max(1, dp(c, 1)), FRAME);
        return d;
    }

    /** Plocha s jemným tmavším okrajem. */
    static GradientDrawable edged(Context c, int color, float radiusPx) {
        GradientDrawable d = round(color, radiusPx);
        d.setStroke(Math.max(1, dp(c, 1)), EDGE);
        return d;
    }

    /** Čtvercové tlačítko se znakem (⋮, ✕, ▲ …). */
    static TextView iconButton(Context c, String glyph, View.OnClickListener l) {
        TextView b = text(c, glyph, 20, TEXT);
        b.setGravity(Gravity.CENTER);
        b.setMinWidth(dp(c, 44));
        b.setMinHeight(dp(c, 44));
        b.setOnClickListener(l);
        b.setBackground(round(0x00000000, dp(c, 22)));
        return b;
    }

    /**
     * Od Androidu 11 kreslíme pod systémové lišty a okraje (lišty i klávesnici) si odsadíme sami –
     * jinak by na Androidu 15+ toolbar zalezl pod navigační lištu nebo klávesnici.
     */
    static void edgeToEdge(Activity a, View root) {
        Window w = a.getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime()
                        | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        } else {
            w.setStatusBarColor(BG);
            w.setNavigationBarColor(BG);
        }
    }
}
