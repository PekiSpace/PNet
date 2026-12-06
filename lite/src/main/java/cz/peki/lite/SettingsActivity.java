package cz.peki.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Nastavení PNet Lite – stejný vzhled jako PNet (RAL 7015 / 7021, jemný tmavší okraj). */
public class SettingsActivity extends Activity {
    private static final int REQ_HOSTS = 1;
    private static final int REQ_BOOKMARKS = 2;
    private SharedPreferences prefs;
    private LinearLayout col;
    private TextView blockInfo;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = Prefs.of(this);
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
        TextView title = Ui.text(this, "Nastavení", 24, Ui.TEXT);
        title.setPadding(dp(14), 0, 0, 0);
        head.addView(title);
        col.addView(head);

        LinearLayout c = card("Vyhledávač");
        List<String[]> eng = new ArrayList<>();
        for (String[] e : Prefs.ENGINES) eng.add(new String[]{e[0], e[1]});
        chips(c, eng, Prefs.searchKey(this), v -> prefs.edit().putString(Prefs.SEARCH, v).apply());

        c = card("Lišta");
        List<String[]> modes = new ArrayList<>();
        modes.add(new String[]{"fixed", "Pevná"});
        modes.add(new String[]{"auto", "Automatická"});
        chips(c, modes, Prefs.barMode(this), v -> prefs.edit().putString(Prefs.BAR_MODE, v).apply());
        note(c, "Lišta je úplně dole a stránka končí nad ní. Automatická zajíždí s prstem při rolování dolů a vrací se při rolování nahoru.");

        c = card("Blokování");
        toggle(c, "Blokovat reklamy a sledování", Prefs.adblock(this), v -> prefs.edit().putBoolean(Prefs.ADBLOCK, v).apply());
        blockInfo = Ui.text(this, "", 13, Ui.TEXT_DIM);
        blockInfo.setPadding(0, dp(6), 0, dp(6));
        c.addView(blockInfo);
        updateBlockInfo();
        listsInfo = Ui.text(this, "", 13, Ui.TEXT);
        listsInfo.setPadding(0, dp(4), 0, dp(6));
        c.addView(listsInfo);
        updateListsInfo();
        button(c, "Aktualizovat seznamy filtrů teď", () -> {
            Filters f = Filters.get(this);
            if (f.busy()) {
                toast("Seznamy se právě stahují");
                return;
            }
            toast("Stahuji seznamy filtrů…");
            f.updateNow(() -> runOnUiThread(() -> {
                updateListsInfo();
                toast("Seznamy aktualizované – platí od dalšího načtení stránky");
            }));
        });
        button(c, "Načíst vlastní seznam (hosts)", () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, REQ_HOSTS);
        });
        button(c, "Smazat vlastní seznam", () -> {
            AdBlock ab = AdBlock.get(this);
            ab.userFile().delete();
            ab.reload();
            updateBlockInfo();
            toast("Vlastní seznam smazán");
        });
        note(c, "Filtry jako v uBlocku: EasyList, EasyPrivacy, uBlock filters a EasyList Czech/Slovak – blokují požadavky "
                + "a schovávají prvky reklam i s místem po nich. Stahují se samy jednou denně (jen ze serverů seznamů, nic se "
                + "neodesílá). Skriptlety uBlocku (+js) a procedurální pravidla WebView spustit neumí. K tomu vestavěný seznam "
                + "domén a tvůj seznam ve formátu hosts.");

        c = card("X (Twitter)");
        button(c, "Ovládací panel pro X", () -> startActivity(new Intent(this, XPanelActivity.class)));
        note(c, "Reklamy, doporučení, reposty, ztlumená slova, čísla pod příspěvky, Grok a další úpravy x.com.");

        c = card("Stránky");
        toggle(c, "JavaScript", Prefs.js(this), v -> prefs.edit().putBoolean(Prefs.JS, v).apply());
        toggle(c, "Cookies třetích stran", Prefs.thirdCookies(this), v -> prefs.edit().putBoolean(Prefs.THIRD_COOKIES, v).apply());
        toggle(c, "Ukládat historii", Prefs.history(this), v -> prefs.edit().putBoolean(Prefs.HISTORY, v).apply());
        toggle(c, "Obnovit panely po spuštění", Prefs.restoreTabs(this), v -> prefs.edit().putBoolean(Prefs.RESTORE, v).apply());
        toggle(c, "Obnovit stránku tažením dolů", Prefs.pullRefresh(this), v -> prefs.edit().putBoolean(Prefs.PULL, v).apply());
        toggle(c, "Tmavé stránky (vynutit)", Prefs.dark(this), v -> prefs.edit().putBoolean(Prefs.DARK, v).apply());
        note(c, "Světlé weby WebView ztmaví samo; weby s vlastním tmavým režimem použijí ten.");
        label(c, "Velikost písma");
        TextView zv = Ui.text(this, Prefs.textZoom(this) + " %", 14, Ui.TEXT_DIM);
        c.addView(zv);
        android.widget.SeekBar zoom = new android.widget.SeekBar(this);
        zoom.setMax(10);
        zoom.setProgress((Math.max(80, Math.min(130, Prefs.textZoom(this))) - 80) / 5);
        zoom.setProgressTintList(ColorStateList.valueOf(Ui.TEXT));
        zoom.setThumbTintList(ColorStateList.valueOf(Ui.TEXT));
        zoom.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar b, int p, boolean user) {
                int z = 80 + p * 5;
                zv.setText(z + " %");
                prefs.edit().putInt(Prefs.TEXT_ZOOM, z).apply();
            }

            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        c.addView(zoom, new LinearLayout.LayoutParams(-1, dp(44)));

        c = card("Hesla");
        toggle(c, "Nabízet uložení hesel", Prefs.pwSave(this), v -> prefs.edit().putBoolean(Prefs.PW_SAVE, v).apply());
        boolean[] busy = {false};
        Switch lock = toggle(c, "Zamykat otiskem prstu / zámkem obrazovky", Vault.get(this).lockOn(), null);
        lock.setOnCheckedChangeListener((b, v) -> {
            if (busy[0]) return;
            Vault vault = Vault.get(this);
            if (v == vault.lockOn()) return;
            Runnable revert = () -> {
                busy[0] = true;
                lock.setChecked(vault.lockOn());
                busy[0] = false;
            };
            if (v && !Vault.lockPossible(this)) {
                toast(Build.VERSION.SDK_INT < 28 ? "Zámek hesel umí PNet Lite od Androidu 9" : "Nejdřív si v telefonu nastav zámek obrazovky");
                revert.run();
                return;
            }
            // zapnutí i vypnutí chce ověření – hesla se přešifrují druhým klíčem
            Auth.prompt(this, v ? "Zamknout hesla" : "Odemknout hesla natrvalo", () -> Auth.run(this, "Hesla", () -> {
                vault.setLock(v);
                toast(v ? "Hesla jsou zamčená otiskem / zámkem obrazovky" : "Hesla už se nezamykají");
            }, revert), revert);
        });
        button(c, "Uložená hesla", () -> startActivity(new Intent(this, PasswordsActivity.class)));
        note(c, "Hesla jsou jen v telefonu, šifrovaná klíčem z úložiště klíčů Androidu (AES-256) – nikam se neposílají. "
                + "Se zámkem je otevřeš otiskem prstu nebo PINem telefonu a zamknou se, když z PNetu odejdeš (po ověření platí 5 minut). "
                + "Kdybys v telefonu zrušil zámek obrazovky, Android klíč smaže a zamčená hesla už nepůjdou otevřít – na to je šifrovaná záloha v Uložených heslech.");

        c = card("Záložky");
        button(c, "Importovat záložky (HTML)", () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, REQ_BOOKMARKS);
        });
        note(c, "Soubor HTML z exportu záložek ve Firefoxu, Chromu, Edge apod. Složky se zachovají, stejné adresy se nepřidají dvakrát.");

        c = card("Schované prvky");
        List<String> hh = Sites.hiddenHosts(this);
        if (hh.isEmpty()) note(c, "Zatím nic. Prvek na stránce schováš v menu → Schovat prvek.");
        for (String h : hh) {
            button(c, h + " (" + Sites.hidden(this, h).size() + ") – zobrazit znovu", () -> {
                Sites.clearHidden(this, h);
                toast("Prvky na " + h + " se zase zobrazí");
                recreate();
            });
        }
        note(c, "Nastavení jednoho webu (písmo, verze pro počítač, blokování, schované prvky, cookies) najdeš v menu klepnutím na název webu.");

        c = card("Oprávnění webů");
        note(c, "Kameru, mikrofon a polohu dostane web jen na svou žádost a s tvým povolením. Volba se pamatuje pro každý web zvlášť.");
        button(c, "Zapomenout povolení a zákazy webů", () -> {
            SharedPreferences.Editor e = prefs.edit();
            for (String k : prefs.getAll().keySet()) if (k.startsWith("perm:")) e.remove(k);
            e.apply();
            toast("Weby se zase zeptají");
        });

        c = card("Data");
        button(c, "Smazat cookies a data webů", () -> {
            CookieManager.getInstance().removeAllCookies(null);
            WebStorage.getInstance().deleteAllData();
            toast("Cookies a data webů smazána");
        });
        button(c, "Vymazat mezipaměť", () -> {
            new WebView(this).clearCache(true);
            toast("Mezipaměť smazána");
        });
        button(c, "Smazat historii", () -> {
            Store.get(this).clearHistory();
            toast("Historie smazána");
        });

        c = card("Výchozí prohlížeč");
        note(c, "Odkazy z jiných aplikací se pak otevřou v PNet Lite.");
        button(c, "Nastavit jako výchozí", () -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
            } catch (Exception e) {
                toast("Otevři Nastavení → Aplikace → Výchozí aplikace");
            }
        });

        String ver = "";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        String wv = "";
        try {
            android.content.pm.PackageInfo p = WebView.getCurrentWebViewPackage();
            if (p != null) wv = "\nWebView " + p.versionName;
        } catch (Exception ignored) {
        }
        TextView about = Ui.text(this, "PNet Lite " + ver + wv + "\n© 2026\n@pekispace", 14, Ui.TEXT_DIM);
        about.setGravity(Gravity.CENTER);
        about.setPadding(0, dp(24), 0, dp(8));
        col.addView(about);

        setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            scroll.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        } else {
            getWindow().setStatusBarColor(Ui.RAL7015);
            getWindow().setNavigationBarColor(Ui.RAL7015);
        }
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
    }

    private TextView listsInfo;

    private void updateListsInfo() {
        Filters f = Filters.get(this);
        StringBuilder b = new StringBuilder();
        java.text.DateFormat df = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT);
        for (String[] l : Filters.LISTS) {
            long u = f.updated(l[0]);
            b.append(l[1]).append(": ");
            if (!f.file(l[0]).exists()) b.append("zatím nestaženo");
            else b.append(f.rules(l[0])).append(" pravidel · ").append(u == 0 ? "?" : df.format(new java.util.Date(u)));
            b.append('\n');
        }
        Filters.Engine e = f.engine();
        if (e != null) b.append("Celkem ").append(e.netCount).append(" síťových a ").append(e.cosCount).append(" pravidel schovávání");
        else b.append(f.busy() ? "Seznamy se načítají…" : "Filtry zatím nejsou načtené");
        listsInfo.setText(b.toString().trim());
    }

    private void updateBlockInfo() {
        AdBlock ab = AdBlock.get(this);
        blockInfo.setText("Domén v seznamu: " + ab.size() + (ab.userFile().exists() ? " (i vlastní seznam)" : "")
                + " · zablokováno od spuštění: " + ab.blocked);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_BOOKMARKS) {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                int added = Store.get(this).importHtml(out.toString("UTF-8"));
                toast(added == 0 ? "Žádné nové záložky" : "Importováno záložek: " + added);
            } catch (Exception e) {
                toast("Soubor nejde načíst");
            }
            return;
        }
        if (req != REQ_HOSTS) return;
        AdBlock ab = AdBlock.get(this);
        File f = ab.userFile();
        try (InputStream in = getContentResolver().openInputStream(uri); FileOutputStream out = new FileOutputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception e) {
            toast("Soubor nejde načíst");
            return;
        }
        ab.reload();
        updateBlockInfo();
        toast("Seznam načten");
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

    private void label(LinearLayout c, String s) {
        TextView t = Ui.text(this, s, 14, Ui.TEXT);
        t.setPadding(0, dp(12), 0, dp(4));
        c.addView(t);
    }

    private void note(LinearLayout c, String s) {
        TextView t = Ui.text(this, s, 13, Ui.TEXT_DIM);
        t.setPadding(0, dp(8), 0, 0);
        c.addView(t);
    }

    interface OnBool {
        void set(boolean v);
    }

    interface OnStr {
        void set(String v);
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

    private void chips(LinearLayout parent, List<String[]> options, String current, OnStr onChange) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        parent.addView(wrap);
        List<TextView> views = new ArrayList<>();
        final String[] selected = {current};
        Runnable paint = () -> {
            for (TextView v : views) {
                boolean on = v.getTag().equals(selected[0]);
                v.setBackground(on ? Ui.edged(this, Ui.RAL7015, dp(18)) : Ui.round(Ui.TILE, dp(18)));
            }
        };
        LinearLayout row = null;
        for (int i = 0; i < options.size(); i++) {
            if (i % 3 == 0) {
                row = new LinearLayout(this);
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
                rl.topMargin = dp(6);
                wrap.addView(row, rl);
            }
            String[] o = options.get(i);
            TextView chip = Ui.text(this, o[1], 14, Ui.TEXT);
            chip.setTag(o[0]);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setPadding(dp(8), dp(9), dp(8), dp(9));
            chip.setOnClickListener(v -> {
                selected[0] = o[0];
                paint.run();
                onChange.set(o[0]);
            });
            views.add(chip);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(i % 3 == 0 ? 0 : dp(6), 0, 0, 0);
            row.addView(chip, lp);
        }
        if (row != null) for (int k = row.getChildCount(); k < 3; k++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
            lp.setMargins(dp(6), 0, 0, 0);
            row.addView(new View(this), lp);
        }
        paint.run();
    }
}
