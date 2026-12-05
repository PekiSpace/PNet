package cz.peki.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Uložená hesla: seznam, zobrazení, úpravy, šifrovaná záloha a import (záloha PNet, CSV z jiných správců). */
public class PasswordsActivity extends Activity {
    private static final int REQ_EXPORT = 1;
    private static final int REQ_IMPORT = 2;
    private LinearLayout list, neverBox;
    private EditText search;
    private byte[] pendingExport;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        // hesla nejdou vyfotit snímkem obrazovky ani vidět v přehledu aplikací
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.RAL7015);
        LinearLayout col = new LinearLayout(this);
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
        TextView title = Ui.text(this, "Hesla", 24, Ui.TEXT);
        title.setPadding(dp(14), 0, 0, 0);
        head.addView(title);
        col.addView(head);

        search = new EditText(this);
        search.setHint("Hledat web nebo jméno");
        search.setHintTextColor(Ui.TEXT_DIM);
        search.setTextColor(Ui.TEXT);
        search.setSingleLine(true);
        search.setBackground(Ui.edged(this, Ui.RAL7021, dp(16)));
        search.setPadding(dp(16), dp(10), dp(16), dp(10));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) {
                render();
            }
        });
        col.addView(search, new LinearLayout.LayoutParams(-1, dp(48)));

        list = card(col);
        LinearLayout tools = card(col);
        button(tools, "Přidat heslo", () -> edit(null));
        button(tools, "Šifrovaná záloha (export)", this::askExport);
        button(tools, "Import (záloha PNet / PNet Lite nebo CSV)", () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, REQ_IMPORT);
        });
        note(tools, "Záloha je zašifrovaná heslem, které si zvolíš (AES-256, PBKDF2) – bez něj ji nikdo neotevře, ani PNet. "
                + "CSV z Chromu, Firefoxu, Proton Pass nebo Bitwardenu jde načíst taky; je to nešifrovaný text, po importu ho smaž.");
        button(tools, "Smazat všechna hesla", () -> new AlertDialog.Builder(this)
                .setTitle("Smazat všechna hesla?")
                .setMessage("Uložená hesla i klíč se smažou. Vrátit to jde jen ze zálohy.")
                .setPositiveButton("Smazat", (d, w) -> {
                    Vault.get(this).wipe();
                    render();
                    toast("Hesla smazána");
                })
                .setNegativeButton("Zrušit", null)
                .show());
        neverBox = card(col);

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
        Auth.run(this, "Zobrazit uložená hesla", () -> {
            Vault.get(this).load();
            render();
        }, this::finish);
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
        // při odchodu ze zamčených hesel se seznam schová a po návratu se znovu ověří
        if (Vault.get(this).lockOn() && !isChangingConfigurations() && !picking && !Auth.active) {
            list.removeAllViews();
            reauth = true;
        }
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        if (!reauth) return;
        reauth = false;
        Auth.run(this, "Zobrazit uložená hesla", () -> {
            Vault.get(this).load();
            render();
        }, this::finish);
    }

    private boolean picking, reauth;

    private void render() {
        Vault v = Vault.get(this);
        list.removeAllViews();
        List<Vault.Login> all;
        try {
            all = new ArrayList<>(v.load());
        } catch (Exception e) {
            note(list, "Hesla jsou zamčená.");
            return;
        }
        java.util.Collections.sort(all, (a, b) -> a.host.compareTo(b.host) != 0 ? a.host.compareTo(b.host) : a.user.compareTo(b.user));
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        int n = 0;
        for (Vault.Login l : all) {
            if (!q.isEmpty() && !l.host.contains(q) && !l.user.toLowerCase(Locale.ROOT).contains(q)) continue;
            n++;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(4), dp(10), dp(4), dp(10));
            row.addView(Ui.line(this, l.host, 16, Ui.TEXT));
            row.addView(Ui.line(this, l.user.isEmpty() ? "(bez jména)" : l.user, 14, Ui.TEXT_DIM));
            row.setOnClickListener(x -> show(l));
            list.addView(row);
        }
        if (n == 0) note(list, all.isEmpty() ? "Zatím žádná hesla. Po přihlášení na webu PNet nabídne uložení." : "Nic nenalezeno.");

        neverBox.removeAllViews();
        TextView t = Ui.text(this, "Weby, kde se hesla neukládají", 17, Ui.TEXT);
        t.setPadding(0, 0, 0, dp(4));
        neverBox.addView(t);
        List<String> nv = new ArrayList<>(v.never());
        java.util.Collections.sort(nv);
        if (nv.isEmpty()) note(neverBox, "Žádné.");
        for (String h : nv) {
            TextView r = Ui.text(this, "✕  " + h, 14, Ui.TEXT);
            r.setPadding(dp(4), dp(8), dp(4), dp(8));
            r.setOnClickListener(x -> {
                v.setNever(h, false);
                render();
            });
            neverBox.addView(r);
        }
    }

    private void show(Vault.Login l) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(20), dp(8), dp(20), 0);
        c.addView(Ui.text(this, l.user.isEmpty() ? "(bez jména)" : l.user, 16, Ui.TEXT));
        TextView pw = Ui.text(this, "••••••••", 16, Ui.TEXT);
        pw.setTypeface(Typeface.MONOSPACE);
        pw.setTextIsSelectable(false);
        pw.setPadding(0, dp(10), 0, dp(4));
        c.addView(pw);
        boolean[] shown = {false};
        TextView toggle = Ui.text(this, "Ukázat heslo", 15, Ui.TEXT_DIM);
        toggle.setPadding(0, dp(8), 0, dp(8));
        toggle.setOnClickListener(x -> {
            shown[0] = !shown[0];
            pw.setText(shown[0] ? l.pass : "••••••••");
            toggle.setText(shown[0] ? "Skrýt heslo" : "Ukázat heslo");
        });
        c.addView(toggle);
        new AlertDialog.Builder(this)
                .setTitle(l.host)
                .setView(c)
                .setItems(new String[]{"Kopírovat heslo", "Kopírovat jméno", "Otevřít web", "Upravit", "Smazat"}, (d, w) -> {
                    if (w == 0) copy("Heslo", l.pass, true);
                    else if (w == 1) copy("Jméno", l.user, false);
                    else if (w == 2) {
                        Intent i = new Intent(this, BrowserActivity.class).setAction(Intent.ACTION_VIEW)
                                .setData(Uri.parse("https://" + l.host + "/"));
                        startActivity(i);
                    } else if (w == 3) edit(l);
                    else new AlertDialog.Builder(this)
                                .setTitle("Smazat heslo?")
                                .setMessage(l.host + "\n" + l.user)
                                .setPositiveButton("Smazat", (dd, ww) -> Auth.run(this, "Smazat heslo", () -> {
                                    Vault.get(this).remove(l);
                                    render();
                                }, null))
                                .setNegativeButton("Zrušit", null)
                                .show();
                })
                .setNegativeButton("Zavřít", null)
                .show();
    }

    private void copy(String label, String text, boolean secret) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData cd = ClipData.newPlainText(label, text);
        if (secret && Build.VERSION.SDK_INT >= 24) {
            // Android 13+: obsah schránky se neukáže v náhledu
            PersistableBundle ex = new PersistableBundle();
            ex.putBoolean("android.content.extra.IS_SENSITIVE", true);
            cd.getDescription().setExtras(ex);
        }
        cm.setPrimaryClip(cd);
        if (Build.VERSION.SDK_INT < 33) toast(label + " zkopírováno");
    }

    /** Přidání (l == null) nebo úprava hesla. */
    private void edit(Vault.Login l) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(20), dp(8), dp(20), 0);
        EditText host = field(c, "Web (např. seznam.cz)", l == null ? "" : l.host, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText user = field(c, "Jméno / e-mail", l == null ? "" : l.user, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        EditText pass = field(c, "Heslo", l == null ? "" : l.pass, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        new AlertDialog.Builder(this)
                .setTitle(l == null ? "Přidat heslo" : "Upravit heslo")
                .setView(c)
                .setPositiveButton("Uložit", (d, w) -> {
                    String h = host.getText().toString().trim().toLowerCase(Locale.ROOT);
                    if (h.contains("://")) h = Uri.parse(h).getHost();
                    else if (h.contains("/")) h = h.substring(0, h.indexOf('/'));
                    String hh = h, u = user.getText().toString().trim(), p = pass.getText().toString();
                    if (hh == null || hh.isEmpty() || p.isEmpty()) {
                        toast("Chybí web nebo heslo");
                        return;
                    }
                    Auth.run(this, "Uložit heslo", () -> {
                        if (l == null) Vault.get(this).put(hh, u, p);
                        else Vault.get(this).update(l, hh, u, p);
                        render();
                    }, null);
                })
                .setNegativeButton("Zrušit", null)
                .show();
    }

    private EditText field(LinearLayout c, String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setInputType(type);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.TEXT_DIM);
        c.addView(e);
        return e;
    }

    // ------------------------------------------------------------------ záloha

    private void askExport() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(20), dp(8), dp(20), 0);
        int pwType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        EditText a = field(c, "Heslo zálohy", "", pwType);
        EditText b = field(c, "Heslo zálohy znovu", "", pwType);
        TextView n = Ui.text(this, "Aspoň 8 znaků. Bez něj zálohu neotevřeš – PNet ho nikde neukládá.", 13, Ui.TEXT_DIM);
        n.setPadding(0, dp(8), 0, 0);
        c.addView(n);
        new AlertDialog.Builder(this)
                .setTitle("Šifrovaná záloha")
                .setView(c)
                .setPositiveButton("Pokračovat", (d, w) -> {
                    String p = a.getText().toString();
                    if (p.length() < 8 || !p.equals(b.getText().toString())) {
                        toast(p.length() < 8 ? "Heslo zálohy je moc krátké" : "Hesla se neshodují");
                        return;
                    }
                    Auth.run(this, "Záloha hesel", () -> {
                        pendingExport = Vault.get(this).export(p.toCharArray());
                        String day = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new java.util.Date());
                        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("application/octet-stream")
                                .putExtra(Intent.EXTRA_TITLE, "PNet-hesla-" + day + ".pnetpw");
                        picking = true;
                        startActivityForResult(i, REQ_EXPORT);
                    }, null);
                })
                .setNegativeButton("Zrušit", null)
                .show();
    }

    @Override
    public void startActivityForResult(Intent intent, int req) {
        picking = true;
        super.startActivityForResult(intent, req);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        picking = false;
        if (res != RESULT_OK || data == null || data.getData() == null) {
            pendingExport = null;
            return;
        }
        Uri uri = data.getData();
        if (req == REQ_EXPORT && pendingExport != null) {
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                out.write(pendingExport);
                toast("Záloha uložena");
            } catch (Exception e) {
                toast("Zálohu nejde uložit");
            }
            pendingExport = null;
            return;
        }
        if (req != REQ_IMPORT) return;
        byte[] bytes;
        try {
            bytes = Vault.read(getContentResolver().openInputStream(uri));
        } catch (Exception e) {
            toast("Soubor nejde načíst");
            return;
        }
        if (Vault.isBackup(bytes)) {
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(dp(20), dp(8), dp(20), 0);
            EditText p = field(c, "Heslo zálohy", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            new AlertDialog.Builder(this)
                    .setTitle("Obnovit ze zálohy")
                    .setView(c)
                    .setPositiveButton("Obnovit", (d, w) -> {
                        List<Vault.Login> in;
                        try {
                            in = Vault.readBackup(bytes, p.getText().toString().toCharArray());
                        } catch (Exception e) {
                            toast("Špatné heslo zálohy nebo poškozený soubor");
                            return;
                        }
                        merge(in);
                    })
                    .setNegativeButton("Zrušit", null)
                    .show();
            return;
        }
        List<Vault.Login> in = Vault.readCsv(new String(bytes, StandardCharsets.UTF_8));
        if (in.isEmpty()) {
            toast("V souboru nejsou žádná hesla (záloha PNet nebo CSV se sloupci url, username, password)");
            return;
        }
        merge(in);
    }

    private void merge(List<Vault.Login> in) {
        Auth.run(this, "Import hesel", () -> {
            int added = Vault.get(this).merge(in);
            render();
            toast("Načteno " + in.size() + " hesel, nových " + added);
        }, null);
    }

    // ------------------------------------------------------------------ stavební kameny

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private LinearLayout card(LinearLayout col) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.edged(this, Ui.RAL7021, dp(20)));
        c.setPadding(dp(16), dp(10), dp(16), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(16);
        col.addView(c, lp);
        return c;
    }

    private void note(LinearLayout c, String s) {
        TextView t = Ui.text(this, s, 13, Ui.TEXT_DIM);
        t.setPadding(0, dp(8), 0, dp(4));
        c.addView(t);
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
