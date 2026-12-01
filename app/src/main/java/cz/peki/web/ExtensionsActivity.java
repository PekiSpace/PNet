package cz.peki.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebExtensionController;

import java.util.ArrayList;
import java.util.List;

/** Rozšíření (.xpi jako ve Firefoxu): seznam, nastavení, zapnutí/vypnutí, odebrání, načtení ze souboru. */
public class ExtensionsActivity extends Activity {
    private static final int REQ_XPI = 1;
    private static final String AMO = "https://addons.mozilla.org/cs/firefox/";

    private LinearLayout list;
    private WebExtensionController controller;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        controller = Gecko.runtime(this).getWebExtensionController();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.RAL7015);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(8), dp(4), dp(8));
        TextView title = Ui.text(this, "Rozšíření", 26, Ui.TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(Ui.iconButton(this, "✕", v -> finish()));
        root.addView(head);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), 0, dp(12), dp(24));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        Ui.edgeToEdge(this, root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Addons.setTop(this);
        render();
    }

    private void render() {
        controller.list().accept(exts -> {
            if (isFinishing()) return;
            list.removeAllViews();
            TextView add = Ui.text(this, "+  Načíst rozšíření ze souboru (.xpi)", 15, Ui.TEXT);
            add.setGravity(Gravity.CENTER);
            add.setPadding(dp(16), dp(14), dp(16), dp(14));
            add.setBackground(Ui.framed(ExtensionsActivity.this, Ui.RAL7021, dp(22)));
            add.setOnClickListener(v -> pick());
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
            alp.topMargin = dp(8);
            list.addView(add, alp);

            TextView amo = Ui.text(this, "Doplňky pro Firefox (addons.mozilla.org)", 15, Ui.TEXT);
            amo.setGravity(Gravity.CENTER);
            amo.setPadding(dp(16), dp(14), dp(16), dp(14));
            amo.setBackground(Ui.framed(ExtensionsActivity.this, Ui.RAL7021, dp(22)));
            amo.setOnClickListener(v -> {
                // „Přidat do Firefoxu“ na webu rovnou nainstaluje
                startActivity(new Intent(this, BrowserActivity.class)
                        .setAction(BrowserActivity.ACTION_OPEN).putExtra(BrowserActivity.EXTRA_URL, AMO));
                finish();
            });
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = dp(8);
            list.addView(amo, mlp);

            TextView note = Ui.text(this, "Jen rozšíření podepsaná Mozillou – na addons.mozilla.org stačí klepnout na „Přidat do Firefoxu“, soubor .xpi odtamtud jde načíst i ručně. Rozšíření se samy neaktualizují – novější verzi načteš stejně ze souboru.", 13, Ui.TEXT_DIM);
            note.setPadding(dp(6), dp(10), dp(6), dp(4));
            list.addView(note);

            List<WebExtension> user = new ArrayList<>();
            if (exts != null) for (WebExtension e : exts) if (!e.isBuiltIn) user.add(e);
            if (user.isEmpty()) {
                TextView empty = Ui.text(this, "Žádná rozšíření.", 14, Ui.TEXT_DIM);
                empty.setPadding(dp(8), dp(16), 0, 0);
                list.addView(empty);
            }
            for (WebExtension e : user) list.addView(row(e), rowParams());
            if (!user.isEmpty()) {
                TextView upd = Ui.text(this, "Zkontrolovat aktualizace", 15, Ui.TEXT);
                upd.setGravity(Gravity.CENTER);
                upd.setPadding(dp(16), dp(14), dp(16), dp(14));
                upd.setBackground(Ui.framed(ExtensionsActivity.this, Ui.RAL7021, dp(22)));
                upd.setOnClickListener(v -> checkUpdates(user, upd));
                LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-1, -2);
                ulp.topMargin = dp(16);
                list.addView(upd, ulp);
                TextView un = Ui.text(this, "Zeptá se addons.mozilla.org jen teď, po klepnutí. Samy od sebe se rozšíření neaktualizují.", 13, Ui.TEXT_DIM);
                un.setPadding(dp(6), dp(8), dp(6), 0);
                list.addView(un);
            }
        }, e -> Toast.makeText(this, Addons.describe(e), Toast.LENGTH_LONG).show());
    }

    private LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        return lp;
    }

    private LinearLayout row(WebExtension e) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12), dp(8), dp(12));
        row.setBackground(Ui.framed(ExtensionsActivity.this, Ui.RAL7021, dp(16)));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_extension);
        icon.setColorFilter(Ui.TEXT);
        row.addView(icon, new LinearLayout.LayoutParams(dp(28), dp(28)));
        if (e.metaData.icon != null) {
            e.metaData.icon.getBitmap(dp(56)).accept(b -> {
                if (b != null) {
                    icon.clearColorFilter();
                    icon.setImageBitmap(b);
                }
            }, x -> { });
        }
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, dp(4), 0);
        texts.addView(Ui.line(this, Addons.name(e), 16, e.metaData.enabled ? Ui.TEXT : Ui.TEXT_DIM));
        String sub = e.metaData.version + (e.metaData.enabled ? "" : " · vypnuto")
                + (e.metaData.allowedInPrivateBrowsing ? " · i v anonymních" : "");
        texts.addView(Ui.line(this, sub, 12, Ui.TEXT_DIM));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        row.setOnClickListener(v -> manage(e));
        return row;
    }

    private void manage(WebExtension e) {
        List<String> labels = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (e.metaData.optionsPageUrl != null && e.metaData.enabled) {
            labels.add("Nastavení");
            acts.add(() -> {
                startActivity(new Intent(this, BrowserActivity.class)
                        .setAction(BrowserActivity.ACTION_OPEN).putExtra(BrowserActivity.EXTRA_URL, e.metaData.optionsPageUrl));
                finish();
            });
        }
        labels.add(e.metaData.enabled ? "Vypnout" : "Zapnout");
        acts.add(() -> (e.metaData.enabled
                ? controller.disable(e, WebExtensionController.EnableSource.USER)
                : controller.enable(e, WebExtensionController.EnableSource.USER))
                .accept(x -> render(), x -> Toast.makeText(this, Addons.describe(x), Toast.LENGTH_LONG).show()));
        labels.add(e.metaData.allowedInPrivateBrowsing ? "Zakázat v anonymních panelech" : "Povolit v anonymních panelech");
        acts.add(() -> controller.setAllowedInPrivateBrowsing(e, !e.metaData.allowedInPrivateBrowsing)
                .accept(x -> render(), x -> Toast.makeText(this, Addons.describe(x), Toast.LENGTH_LONG).show()));
        labels.add("Odebrat");
        acts.add(() -> new AlertDialog.Builder(this)
                .setMessage("Odebrat " + Addons.name(e) + " i s jeho nastavením?")
                .setPositiveButton("Odebrat", (d, w) -> controller.uninstall(e)
                        .accept(x -> render(), x -> Toast.makeText(this, Addons.describe(x), Toast.LENGTH_LONG).show()))
                .setNegativeButton("Zrušit", null)
                .show());
        new AlertDialog.Builder(this)
                .setTitle(Addons.name(e) + " " + e.metaData.version)
                .setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .show();
    }

    /** Aktualizace z addons.mozilla.org – postupně pro každé rozšíření, na konci shrnutí. */
    private void checkUpdates(List<WebExtension> exts, TextView button) {
        button.setEnabled(false);
        button.setText("Kontroluji…");
        List<String> updated = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        checkNext(exts, 0, updated, failed, button);
    }

    private void checkNext(List<WebExtension> exts, int i, List<String> updated, List<String> failed, TextView button) {
        if (isFinishing()) return;
        if (i >= exts.size()) {
            StringBuilder msg = new StringBuilder();
            msg.append(updated.isEmpty() ? "Všechno je aktuální." : "Aktualizováno: " + String.join(", ", updated));
            if (!failed.isEmpty()) msg.append("\n\nNepovedlo se: ").append(String.join(", ", failed))
                    .append("\n(nová verze může chtít další oprávnění – nainstaluj ji ručně z addons.mozilla.org)");
            new AlertDialog.Builder(this).setTitle("Rozšíření").setMessage(msg).setPositiveButton("OK", null).show();
            render();
            return;
        }
        WebExtension e = exts.get(i);
        String old = e.metaData.version;
        controller.update(e).accept(n -> {
            if (n != null && n.metaData.version != null && !n.metaData.version.equals(old)) {
                updated.add(Addons.name(n) + " " + n.metaData.version);
            }
            checkNext(exts, i + 1, updated, failed, button);
        }, x -> {
            failed.add(Addons.name(e));
            checkNext(exts, i + 1, updated, failed, button);
        });
    }

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/x-xpinstall", "application/zip", "application/octet-stream"});
        try {
            startActivityForResult(i, REQ_XPI);
        } catch (Exception e) {
            Toast.makeText(this, "Není čím vybrat soubor", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_XPI || res != RESULT_OK || data == null || data.getData() == null) return;
        Addons.setTop(this);
        Addons.installUri(this, data.getData(), ext -> render());
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
