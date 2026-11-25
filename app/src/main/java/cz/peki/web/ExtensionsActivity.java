package cz.peki.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** Rozšíření = uživatelské skripty (.user.js) a styly (.user.css). */
public class ExtensionsActivity extends Activity {
    private static final int REQ_FILE = 1;

    private Extensions ext;
    private LinearLayout content;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ext = Extensions.get(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(8), dp(4), dp(8));
        head.addView(Ui.text(this, "Rozšíření", 22, Ui.TEXT), new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(Ui.iconButton(this, "✕", v -> finish()));
        root.addView(head);

        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), 0, dp(12), dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
        Ui.edgeToEdge(this, root);
        render();
    }

    private void render() {
        content.removeAllViews();
        TextView hint = Ui.text(this, "Skript nainstaluješ klepnutím na odkaz končící .user.js (třeba na Greasy Fork), "
                + "styl odkazem .user.css (UserStyles.world). Aktualizace se kontrolují samy jednou denně.", 13, Ui.TEXT_DIM);
        hint.setPadding(dp(4), dp(4), dp(4), dp(8));
        content.addView(hint);

        if (ext.all().isEmpty()) {
            TextView empty = Ui.text(this, "Zatím nic nainstalovaného.", 14, Ui.TEXT_DIM);
            empty.setPadding(dp(4), dp(8), 0, dp(8));
            content.addView(empty);
        }

        for (UserExt e : ext.all()) {
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(dp(14), dp(12), dp(6), dp(12));
            c.setBackground(Ui.round(Ui.CARD, dp(14)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            content.addView(c, lp);

            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            String kind = UserExt.CSS.equals(e.type) ? "styl" : "skript";
            texts.addView(Ui.line(this, e.name, 15, Ui.TEXT));
            texts.addView(Ui.line(this, kind + (e.version.isEmpty() ? "" : " · " + e.version)
                    + (e.updated > 0 ? " · " + DateUtils.getRelativeTimeSpanString(e.updated) : ""), 12, Ui.ACCENT_LIGHT));
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            Switch sw = new Switch(this);
            sw.setChecked(e.enabled);
            sw.setOnCheckedChangeListener((b, on) -> ext.setEnabled(e, on));
            row.addView(sw);
            row.addView(Ui.iconButton(this, "✕", v -> new AlertDialog.Builder(this)
                    .setMessage("Odebrat „" + e.name + "“?")
                    .setPositiveButton("Odebrat", (d, w) -> {
                        ext.remove(e);
                        render();
                    })
                    .setNegativeButton("Zrušit", null)
                    .show()));
            c.addView(row);

            if (!e.description.isEmpty()) {
                TextView d = Ui.text(this, e.description, 12, Ui.TEXT_DIM);
                d.setMaxLines(2);
                d.setEllipsize(TextUtils.TruncateAt.END);
                d.setPadding(0, dp(4), dp(8), 0);
                c.addView(d);
            }
            TextView where = Ui.line(this, "Běží na: " + matchSummary(e), 12, Ui.TEXT_DIM);
            where.setPadding(0, dp(4), dp(8), 0);
            c.addView(where);
            if (e.error != null) {
                TextView err = Ui.text(this, e.error, 12, Ui.WARN);
                err.setPadding(0, dp(4), dp(8), 0);
                c.addView(err);
            }
        }

        content.addView(button(ext.isBusy() ? "Kontroluji aktualizace…" : "Zkontrolovat aktualizace", () -> {
            ext.updateAll((n, err) -> {
                Toast.makeText(this, n == 0 ? "Vše je aktuální" : "Aktualizováno: " + n, Toast.LENGTH_SHORT).show();
                render();
            });
            render();
        }));
        content.addView(button("Přidat ze souboru", () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_FILE);
        }));
    }

    static String matchSummary(UserExt e) {
        if (e.matchText.isEmpty()) return "všech stránkách";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < e.matchText.size() && i < 4; i++) {
            if (i > 0) b.append(", ");
            b.append(e.matchText.get(i));
        }
        if (e.matchText.size() > 4) b.append(" … (+").append(e.matchText.size() - 4).append(')');
        return b.toString();
    }

    /** Potvrzovací dialog instalace – používá ho i prohlížeč při klepnutí na .user.js / .user.css. */
    static void confirmInstall(Activity a, Extensions.Pending p, Runnable after) {
        UserExt e = p.ext;
        String kind = UserExt.CSS.equals(e.type) ? "styl" : "skript";
        StringBuilder msg = new StringBuilder();
        msg.append(e.name);
        if (!e.version.isEmpty()) msg.append("  ").append(e.version);
        if (!e.description.isEmpty()) msg.append("\n\n").append(e.description);
        msg.append("\n\nBěží na: ").append(matchSummary(e));
        if (!e.requires.isEmpty()) msg.append("\n\nStáhne knihovny: ").append(e.requires.size());
        if (e.error != null) msg.append("\n\n⚠ ").append(e.error);
        AlertDialog.Builder b = new AlertDialog.Builder(a)
                .setTitle("Nainstalovat " + kind + "?")
                .setMessage(msg)
                .setNegativeButton("Zrušit", null);
        if (e.error == null) {
            b.setPositiveButton("Instalovat", (d, w) -> Extensions.get(a).install(p, (done, err) -> {
                Toast.makeText(a, err != null ? err : "Nainstalováno: " + done.name, Toast.LENGTH_SHORT).show();
                if (err == null && after != null) after.run();
            }));
        }
        b.show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_FILE || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String name = null;
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        }
        ext.fromFile(uri, name, (p, err) -> {
            if (p == null) Toast.makeText(this, err, Toast.LENGTH_SHORT).show();
            else confirmInstall(this, p, this::render);
        });
    }

    private TextView button(String label, Runnable r) {
        TextView b = Ui.text(this, label, 15, Ui.TEXT);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, dp(12), 0, dp(12));
        b.setBackground(Ui.round(Ui.CARD_HI, dp(22)));
        b.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
