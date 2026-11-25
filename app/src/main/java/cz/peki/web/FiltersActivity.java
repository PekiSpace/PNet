package cz.peki.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.content.res.ColorStateList;

/** Nastavení blokování reklam: vypínač, seznamy filtrů, přidání z adresy nebo ze souboru. */
public class FiltersActivity extends Activity {
    private static final int REQ_FILE = 1;

    private Filters filters;
    private LinearLayout content;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        filters = Filters.get(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(8), dp(4), dp(8));
        head.addView(Ui.text(this, "Blokování reklam", 22, Ui.TEXT), new LinearLayout.LayoutParams(0, -2, 1f));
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

        LinearLayout main = card();
        Switch sw = new Switch(this);
        sw.setText("Blokovat reklamy a sledování");
        sw.setTextColor(Ui.TEXT);
        sw.setTextSize(16);
        sw.setChecked(filters.isEnabled());
        sw.setOnCheckedChangeListener((b, on) -> filters.setEnabled(on));
        main.addView(sw);
        TextView info = Ui.text(this, filters.isBusy() ? "Stahuji seznamy…" : "Pravidel v paměti: " + filters.ruleCount(), 13, Ui.TEXT_DIM);
        info.setPadding(0, dp(6), 0, 0);
        main.addView(info);
        TextView note = Ui.text(this, "Jádro rozumí syntaxi uBlock Origin: síťová pravidla, skrývání prvků a skriptlety. Seznamy z adres se aktualizují samy každé 4 dny.", 12, Ui.TEXT_DIM);
        note.setPadding(0, dp(6), 0, 0);
        main.addView(note);

        TextView title = Ui.text(this, "Seznamy filtrů", 14, Ui.TEXT_DIM);
        title.setPadding(dp(4), dp(16), 0, dp(4));
        content.addView(title);

        for (Filters.Sub l : filters.lists()) {
            LinearLayout c = card();
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            CheckBox cb = new CheckBox(this);
            cb.setChecked(l.enabled);
            cb.setButtonTintList(ColorStateList.valueOf(Ui.ACCENT));
            cb.setOnCheckedChangeListener((b, on) -> {
                filters.setListEnabled(l.id, on);
                content.postDelayed(this::render, 600);
            });
            row.addView(cb);
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(Ui.line(this, l.name, 15, Ui.TEXT));
            String sub = (l.url != null ? BrowserActivity.displayUrl(l.url) : "ze souboru") + (l.trusted ? " · důvěryhodný" : "");
            texts.addView(Ui.line(this, sub, 12, Ui.ACCENT_LIGHT));
            String stat;
            if (l.error != null) stat = l.error;
            else if (l.updated == 0) stat = "Zatím nestaženo";
            else stat = l.rules + " pravidel · " + DateUtils.getRelativeTimeSpanString(l.updated);
            texts.addView(Ui.line(this, stat, 12, l.error != null ? Ui.WARN : Ui.TEXT_DIM));
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            row.addView(Ui.iconButton(this, "✕", v -> new AlertDialog.Builder(this)
                    .setMessage("Odebrat seznam „" + l.name + "“?")
                    .setPositiveButton("Odebrat", (d, w) -> {
                        filters.remove(l.id);
                        content.postDelayed(this::render, 300);
                    })
                    .setNegativeButton("Zrušit", null)
                    .show()));
            c.addView(row);
        }

        content.addView(button("Aktualizovat teď", () -> {
            filters.updateAll(true, this::render);
            render();
        }));
        content.addView(button("Přidat seznam z adresy", this::askUrl));
        content.addView(button("Přidat seznam ze souboru", () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_FILE);
        }));
    }

    private void askUrl() {
        EditText in = new EditText(this);
        in.setHint("https://…/filtr.txt");
        in.setSingleLine(true);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), 0);
        wrap.addView(in, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this)
                .setTitle("Adresa seznamu")
                .setMessage("Adblock formát (EasyList…) nebo hosts soubor.")
                .setView(wrap)
                .setPositiveButton("Přidat", (d, w) -> {
                    String u = in.getText().toString().trim();
                    if (!u.startsWith("http://") && !u.startsWith("https://")) return;
                    filters.addUrl(u, this::render);
                    render();
                })
                .setNegativeButton("Zrušit", null)
                .show();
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
        filters.addFile(uri, name, this::render);
        render();
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(12), dp(10), dp(12));
        c.setBackground(Ui.round(Ui.CARD, dp(14)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        content.addView(c, lp);
        return c;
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
