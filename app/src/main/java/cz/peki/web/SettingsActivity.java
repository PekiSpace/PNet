package cz.peki.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import org.mozilla.geckoview.StorageController;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Nastavení prohlížeče – stejné rozvržení jako v Pekey: hlavní nabídka sekcí a karty s volbami. */
public class SettingsActivity extends Activity {

    private enum Section {
        BLOCK("Blokování reklam", "Filtry jako v uBlocku, seznamy, weby"),
        SEARCH("Vyhledávání", "Vyhledávač, návrhy, panely"),
        PRIVACY("Soukromí", "Cookies, historie, hesla, mazání dat"),
        LOOK("Vzhled a ovládání", "Lišta, písmo, tmavé weby"),
        CONTENT("Obsah webů", "JavaScript, vyskakovací okna, schované prvky");

        final String title, subtitle;

        Section(String title, String subtitle) {
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    private LinearLayout root;
    private ScrollView scroll;
    private SharedPreferences prefs;
    private Section section;
    private Object backCallback;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = Prefs.of(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(8), dp(16), dp(32));
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.RAL7015);
        scroll.addView(root);
        setContentView(scroll);
        Ui.edgeToEdge(this, scroll);
        if (Build.VERSION.SDK_INT >= 33) backCallback = (OnBackInvokedCallback) this::showMain;
        showMain();
        // rovnou sekce (menu prohlížeče → Blokování reklam)
        String sec = getIntent().getStringExtra("section");
        if (sec != null) {
            try {
                showSection(Section.valueOf(sec));
            } catch (Exception ignored) {
            }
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

    @Override
    protected void onResume() {
        super.onResume();
        if (section == null) showMain();   // počty v Blokování / Rozšíření
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (section != null) showMain();
        else super.onBackPressed();
    }

    private void setBackHandling(boolean inSection) {
        if (Build.VERSION.SDK_INT < 33) return;
        OnBackInvokedCallback cb = (OnBackInvokedCallback) backCallback;
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(cb);
        if (inSection) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
    }

    // ------------------------------------------------------------------ hlavní nabídka

    private void showMain() {
        section = null;
        setBackHandling(false);
        root.removeAllViews();
        header();

        LinearLayout list = sectionList();
        for (Section s : Section.values()) {
            addRow(list, s.title, s.subtitle, () -> showSection(s));
        }

        LinearLayout more = sectionList();
        addRow(more, "Rozšíření", "uBlock Origin a další z .xpi (addons.mozilla.org)",
                () -> startActivity(new Intent(this, ExtensionsActivity.class)));
        addRow(more, "Oblíbené", "Záložky, složky, import a export HTML",
                () -> startActivity(new Intent(this, BookmarksActivity.class)));
        addRow(more, "Historie", "Prohlížené stránky",
                () -> startActivity(new Intent(this, HistoryActivity.class)));
        addRow(more, "Hesla", "Uložená přihlášení, zámek otiskem, záloha",
                () -> startActivity(new Intent(this, PasswordsActivity.class)));
        addRow(more, "Stahování", "Stažené soubory a videa",
                () -> startActivity(new Intent(this, DownloadsActivity.class)));

        LinearLayout b = card("Záloha");
        note(b, "Nastavení, oblíbené, písmo po webech a oprávnění webů v jednom souboru. Historie, cookies a rozšíření se nezálohují – uBO má vlastní zálohu ve svém nastavení.");
        button(b, "Uložit zálohu", false, () -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, "pbrowser-zaloha.json");
            startActivityForResult(i, REQ_BACKUP);
        });
        button(b, "Obnovit ze zálohy", false, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, REQ_RESTORE);
        });

        LinearLayout c = card("Výchozí prohlížeč");
        note(c, "Odkazy z jiných aplikací se pak otevřou v PNetu.");
        button(c, "Nastavit jako výchozí", true, this::askDefaultBrowser);

        footer();
        scroll.scrollTo(0, 0);
    }

    private void header() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutParams(params(16));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        row.addView(icon, new LinearLayout.LayoutParams(dp(56), dp(56)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, 0, 0);
        TextView title = Ui.text(this, "PNet", 28, Ui.TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        texts.addView(title);
        texts.addView(Ui.text(this, "Prohlížeč bez sledování · jádro Gecko (Firefox)", 13, Ui.TEXT_DIM));
        row.addView(texts);
        root.addView(row);
    }

    private LinearLayout sectionList() {
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackground(edged(Ui.RAL7021, 20));
        list.setPadding(dp(4), dp(4), dp(4), dp(4));
        list.setLayoutParams(params(16));
        root.addView(list);
        return list;
    }

    private void addRow(LinearLayout list, String title, String subtitle, Runnable onClick) {
        if (list.getChildCount() > 0) {
            View div = new View(this);
            div.setBackgroundColor(Ui.EDGE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
            lp.setMarginStart(dp(16));
            lp.setMarginEnd(dp(16));
            list.addView(div, lp);
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(14), dp(14), dp(14));
        row.setBackground(rounded(Ui.RAL7021, 16));
        row.setClickable(true);
        row.setOnClickListener(v -> onClick.run());
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(this, title, 17, Ui.TEXT);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        texts.addView(t);
        texts.addView(Ui.text(this, subtitle, 13, Ui.TEXT_DIM));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(Ui.text(this, "›", 24, Ui.TEXT));
        list.addView(row);
    }

    private void footer() {
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        TextView t = Ui.text(this, "PNet " + version + "\n© 2026\n@pekispace", 13, Ui.TEXT_DIM);
        t.setGravity(Gravity.CENTER);
        t.setLayoutParams(params(32));
        root.addView(t);
    }

    // ------------------------------------------------------------------ sekce

    private void showSection(Section s) {
        section = s;
        setBackHandling(true);
        root.removeAllViews();
        sectionHeader(s.title);
        switch (s) {
            case BLOCK:
                buildBlock();
                break;
            case SEARCH:
                buildSearch();
                break;
            case PRIVACY:
                buildPrivacy();
                break;
            case LOOK:
                buildLook();
                break;
            case CONTENT:
                buildContent();
                break;
        }
        footer();
        scroll.scrollTo(0, 0);
    }

    private void sectionHeader(String title) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutParams(params(12));
        TextView back = Ui.text(this, "‹", 30, Ui.TEXT);
        back.setGravity(Gravity.CENTER);
        back.setBackground(edged(Ui.RAL7021, 22));
        back.setClickable(true);
        back.setOnClickListener(v -> showMain());
        row.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView t = Ui.text(this, title, 26, Ui.TEXT);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setPadding(dp(14), 0, 0, 0);
        row.addView(t);
        root.addView(row);
    }

    private TextView listsInfo;

    private void buildBlock() {
        AdFilters f = AdFilters.get(this);
        LinearLayout c = card("Blokování");
        toggle(c, "Blokovat reklamy a sledování", Prefs.adblock(this), v -> {
            put(Prefs.ADBLOCK, v);
            f.sendConfig();
        });
        listsInfo = Ui.text(this, "", 13, Ui.TEXT);
        listsInfo.setPadding(0, dp(4), 0, dp(6));
        c.addView(listsInfo);
        updateListsInfo();
        button(c, "Aktualizovat seznamy filtrů teď", false, () -> {
            if (f.busy()) {
                toast("Seznamy se právě stahují");
                return;
            }
            toast("Stahuji seznamy filtrů…");
            f.updateNow(() -> {
                toast("Seznamy staženy – načítají se, platí od dalšího načtení stránky");
                if (section == Section.BLOCK) root.postDelayed(this::updateListsInfo, 3000);
            });
        });
        button(c, "Načíst vlastní seznam (hosts)", false, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, REQ_HOSTS);
        });
        if (f.userFile().exists()) {
            button(c, "Smazat vlastní seznam (" + f.userHosts() + " domén)", false, () -> {
                f.userFile().delete();
                f.hostsChanged();
                toast("Vlastní seznam smazán");
                showSection(Section.BLOCK);
            });
        }
        note(c, "Filtry jako v uBlocku (stejné jako v PNet Lite): EasyList, EasyPrivacy, uBlock filters a EasyList Czech/Slovak – "
                + "blokují požadavky a schovávají prvky reklam i s místem po nich. Stahují se samy jednou denně (jen ze serverů "
                + "seznamů, nic se neodesílá). Skriptlety uBlocku (+js) a procedurální pravidla vestavěné blokování nespouští. "
                + "K tomu vestavěný seznam domén a tvůj seznam ve formátu hosts. Na webu ho vypneš v nastavení webu (klepnutí na "
                + "název webu v menu), co se blokuje, ukáže menu → Blokování na stránce. Když používáš i uBlock Origin, "
                + "vestavěné blokování můžeš vypnout.");

        List<String> sites = AdFilters.customSites(this);
        if (!sites.isEmpty()) {
            c = card("Weby");
            for (String h : sites) {
                boolean off = AdFilters.noBlock(this, h);
                List<String> allow = AdFilters.allowed(this, h);
                String what = off ? "blokování vypnuté" : "povoleno: " + String.join(", ", allow);
                button(c, h + " · " + what + "  ✕", false, () -> {
                    f.setNoBlock(h, false);
                    for (String d : AdFilters.allowed(this, h)) f.setAllowed(h, d, false);
                    showSection(Section.BLOCK);
                });
            }
            note(c, "Klepnutím vrátíš webu normální blokování.");
        }
    }

    private void updateListsInfo() {
        if (listsInfo == null) return;
        AdFilters f = AdFilters.get(this);
        StringBuilder b = new StringBuilder();
        java.text.DateFormat df = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT);
        for (String[] l : AdFilters.LISTS) {
            long u = f.updated(l[0]);
            b.append(l[1]).append(": ");
            if (!f.file(l[0]).exists()) b.append("zatím nestaženo");
            else b.append(f.rules(l[0])).append(" pravidel · ").append(u == 0 ? "?" : df.format(new java.util.Date(u)));
            b.append('\n');
        }
        listsInfo.setText(b.toString().trim());
        JSONObject q = new JSONObject();
        try {
            q.put("cmd", "stats");
        } catch (Exception ignored) {
        }
        Helper.get(this).backgroundRequest(q, r -> {
            if (listsInfo == null || section != Section.BLOCK) return;
            StringBuilder x = new StringBuilder(b.toString().trim()).append('\n');
            if (r instanceof JSONObject && ((JSONObject) r).optBoolean("ready")) {
                JSONObject o = (JSONObject) r;
                x.append("Celkem ").append(o.optInt("net")).append(" síťových a ").append(o.optInt("cos"))
                        .append(" pravidel schovávání · domén v seznamu ").append(o.optInt("hosts"))
                        .append(" · zablokováno od spuštění: ").append(o.optInt("blocked"));
            } else {
                x.append(f.busy() ? "Seznamy se stahují…" : r == null ? "Blokování se načte se spuštěním prohlížeče" : "Seznamy se načítají…");
            }
            listsInfo.setText(x.toString());
        });
    }

    private void buildSearch() {
        LinearLayout c = card("Vyhledávač");
        List<String[]> opts = new ArrayList<>();
        for (String[] e : Prefs.ENGINES) opts.add(new String[]{e[0], e[1]});
        chips(c, null, opts, Prefs.searchKey(this), v -> prefs.edit().putString(Prefs.SEARCH, v).apply());
        note(c, "Text bez tečky v adresním řádku se pošle sem.");

        c = card("Adresní řádek a panely");
        toggle(c, "Návrhy z historie při psaní", Prefs.suggest(this), v -> put(Prefs.SUGGEST, v));
        toggle(c, "Obnovit otevřené panely po spuštění", Prefs.restoreTabs(this), v -> put(Prefs.RESTORE_TABS, v));
    }

    private void buildPrivacy() {
        LinearLayout c = card("Ochrana");
        toggle(c, "Ukládat historii", Prefs.history(this), v -> put(Prefs.HISTORY, v));
        toggle(c, "Povolit cookies třetích stran", Prefs.thirdPartyCookies(this), v -> put(Prefs.THIRD_PARTY_COOKIES, v));
        note(c, "Cookies třetích stran používají hlavně sledovací služby. Zapni je, jen když nějaké přihlášení bez nich nefunguje.");
        note(c, "Gecko nehlásí Mozille statistiky a neposílá adresy ke kontrole Safe Browsing. Vypnuté je i DNS přes HTTPS, přednačítání a aktualizace z Mozilly.");

        toggle(c, "Jen HTTPS", Prefs.httpsOnly(this), v -> put(Prefs.HTTPS_ONLY, v));
        note(c, "Adresy http:// se otevřou zabezpečeně. Když web HTTPS neumí, zeptá se, jestli ho otevřít i tak.");

        c = card("Oprávnění webů");
        note(c, "Kamera, mikrofon, poloha a chráněný obsah se povolují jen po dotazu, pro každý web zvlášť.");
        android.content.SharedPreferences perms = Prefs.perms(this);
        java.util.List<String> keys = new java.util.ArrayList<>(perms.getAll().keySet());
        java.util.Collections.sort(keys);
        if (keys.isEmpty()) note(c, "Zatím žádný web nic nemá.");
        for (String k : keys) {
            String[] hk = k.split("\\|");
            if (hk.length != 2) continue;
            String what = hk[1].equals("camera") ? "kamera" : hk[1].equals("mic") ? "mikrofon" : hk[1].equals("location") ? "poloha" : "DRM";
            boolean allow = perms.getBoolean(k, false);
            button(c, hk[0] + " · " + what + ": " + (allow ? "povoleno" : "zakázáno") + "  ✕", false, () -> {
                perms.edit().remove(k).apply();
                showSection(Section.PRIVACY);
            });
        }

        c = card("Hesla");
        toggle(c, "Nabízet uložení hesel", Prefs.pwSave(this), v -> put(Prefs.PW_SAVE, v));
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
                toast(Build.VERSION.SDK_INT < 28 ? "Zámek hesel umí PNet od Androidu 9" : "Nejdřív si v telefonu nastav zámek obrazovky");
                revert.run();
                return;
            }
            // zapnutí i vypnutí chce ověření – hesla se přešifrují druhým klíčem
            Auth.prompt(this, v ? "Zamknout hesla" : "Odemknout hesla natrvalo", () -> Auth.run(this, "Hesla", () -> {
                vault.setLock(v);
                toast(v ? "Hesla jsou zamčená otiskem / zámkem obrazovky" : "Hesla už se nezamykají");
            }, revert), revert);
        });
        button(c, "Uložená hesla", false, () -> startActivity(new Intent(this, PasswordsActivity.class)));
        note(c, "Hesla jsou jen v telefonu, šifrovaná klíčem z úložiště klíčů Androidu (AES-256) – nikam se neposílají. "
                + "Po přihlášení na webu PNet nabídne uložení, příště přihlášení vyplní sám (víc účtů = výběr po klepnutí do pole). "
                + "Se zámkem je otevřeš otiskem prstu nebo PINem telefonu a zamknou se, když z PNetu odejdeš (po ověření platí 5 minut). "
                + "Kdybys v telefonu zrušil zámek obrazovky, Android klíč smaže a zamčená hesla už nepůjdou otevřít – na to je šifrovaná záloha v Uložených heslech "
                + "(jde načíst i do PNet Lite a naopak).");

        c = card("Přihlašování");
        toggle(c, "Vyplňování z jiného správce hesel (Android)", Prefs.autofill(this), v -> put(Prefs.AUTOFILL, v));
        android.view.autofill.AutofillManager am = getSystemService(android.view.autofill.AutofillManager.class);
        boolean service = am != null && am.isEnabled();
        note(c, service ? "Služba automatického vyplňování je zapnutá. Nabídka se ukáže po klepnutí do pole."
                : "Služba automatického vyplňování není nastavená. Vyber svůj správce hesel v nastavení Androidu.");
        button(c, "Nastavení automatického vyplňování v Androidu", false, this::openAutofillSettings);

        c = card("Mazání dat");
        button(c, "Vymazat historii", false, () -> confirm("Smazat celou historii?", () -> {
            HistoryDb.get(this).clear();
            toast("Historie smazána");
        }));
        button(c, "Vymazat cookies a data webů", false, () -> confirm("Smazat cookies, přihlášení a uložená data všech webů?", () ->
                Gecko.runtime(this).getStorageController().clearData(StorageController.ClearFlags.COOKIES
                        | StorageController.ClearFlags.SITE_DATA | StorageController.ClearFlags.DOM_STORAGES
                        | StorageController.ClearFlags.AUTH_SESSIONS).accept(v -> toast("Cookies a data webů smazána"), e -> toast("Nepovedlo se")))
        );
        button(c, "Vymazat mezipaměť", false, () ->
                Gecko.runtime(this).getStorageController().clearData(StorageController.ClearFlags.NETWORK_CACHE
                        | StorageController.ClearFlags.IMAGE_CACHE).accept(v -> toast("Mezipaměť smazána"), e -> toast("Nepovedlo se")));
    }

    private void buildLook() {
        LinearLayout c = card("Lišta");
        List<String[]> modes = new ArrayList<>();
        modes.add(new String[]{"fixed", "Pevná"});
        modes.add(new String[]{"auto", "Automatická"});
        chips(c, "Spodní lišta", modes, Prefs.barMode(this), v -> prefs.edit().putString(Prefs.BAR_MODE, v).apply());
        note(c, "Lišta je úplně dole a stránka končí nad ní. Automatická zajíždí s rolováním dolů a vrací se při rolování nahoru.");
        toggle(c, "Přepínat panely tahem po adrese", Prefs.swipeTabs(this), v -> put(Prefs.SWIPE_TABS, v));
        toggle(c, "Obnovit stránku tažením dolů", Prefs.pullRefresh(this), v -> put(Prefs.PULL_REFRESH, v));
        toggle(c, "Zpět a vpřed tahem od okraje", Prefs.edgeSwipe(this), v -> put(Prefs.EDGE_SWIPE, v));
        note(c, "S navigací gesty patří levý okraj systémovému „zpět“ (v prohlížeči stejně vrací stránku); vpřed jde tahem od pravého okraje uprostřed výšky.");

        c = card("Stránky");
        slider(c, "Velikost písma", 50, 200, 10, Prefs.textZoom(this), "%", v -> prefs.edit().putInt(Prefs.TEXT_ZOOM, v).apply());
        note(c, "Pro jednotlivé weby: menu → Velikost písma → Pamatovat pro web.");
        int perSite = getSharedPreferences("zoom", MODE_PRIVATE).getAll().size();
        if (perSite > 0) button(c, "Zapomenout písmo pro weby (" + perSite + ")", false, () -> {
            getSharedPreferences("zoom", MODE_PRIVATE).edit().clear().apply();
            toast("Hotovo");
            showSection(Section.LOOK);
        });
    }

    private void buildContent() {
        LinearLayout c = card("Obsah");
        toggle(c, "JavaScript", Prefs.javascript(this), v -> put(Prefs.JAVASCRIPT, v));
        note(c, "Bez JavaScriptu je většina webů rychlejší, ale spousta jich nebude fungovat.");
        toggle(c, "Vyskakovací okna i bez klepnutí", Prefs.popups(this), v -> put(Prefs.POPUPS, v));
        note(c, "Projeví se po novém spuštění aplikace (zavři ji v přehledu aplikací).");
        toggle(c, "Nové panely ve verzi pro počítač", Prefs.desktop(this), v -> put(Prefs.DESKTOP, v));

        c = card("Schované prvky");
        note(c, "Prvky schované přes menu → Schovat prvek, podle webu. Klepnutím je na webu zase ukážeš.");
        android.content.SharedPreferences hidden = Prefs.hidden(this);
        java.util.List<String> hosts = new java.util.ArrayList<>(hidden.getAll().keySet());
        java.util.Collections.sort(hosts);
        if (hosts.isEmpty()) note(c, "Zatím nic.");
        for (String h : hosts) {
            int n = Prefs.hiddenFor(this, h).size();
            button(c, h + " · " + n + (n == 1 ? " prvek" : n < 5 ? " prvky" : " prvků") + "  ✕", false, () -> {
                hidden.edit().remove(h).apply();
                showSection(Section.CONTENT);
            });
        }

        c = card("Video a zvuk");
        toggle(c, "Přehrávat zvuk na pozadí", Prefs.bgAudio(this), v -> {
            put(Prefs.BG_AUDIO, v);
            if (v && Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 30);
            }
        });
        note(c, "Hudba a podcasty hrají dál i po odchodu z aplikace. Ovládání (přehrát, pozastavit, posun) je v oznámení a na zamčené obrazovce.");
        note(c, "Video na celou obrazovku přejde při odchodu z aplikace do okénka (obraz v obraze). Ručně: podrž prst na videu → Obraz v obraze.");
    }

    /** Systémová obrazovka výběru služby automatického vyplňování (nemá veřejnou akci – zkouší se postupně). */
    private void openAutofillSettings() {
        String[] actions = {"android.settings.CREDENTIAL_PROVIDER", "android.settings.AUTOFILL_SETTINGS", Settings.ACTION_SETTINGS};
        for (String a : actions) {
            try {
                startActivity(new Intent(a));
                return;
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ záloha

    private static final int REQ_BACKUP = 11, REQ_RESTORE = 12, REQ_HOSTS = 13;

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri uri = data.getData();
        if (req == REQ_HOSTS) {
            AdFilters f = AdFilters.get(this);
            try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                 java.io.FileOutputStream out = new java.io.FileOutputStream(f.userFile())) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } catch (Exception e) {
                toast("Soubor nejde načíst");
                return;
            }
            f.hostsChanged();
            toast("Seznam načten (" + f.userHosts() + " domén)");
            if (section == Section.BLOCK) showSection(Section.BLOCK);
            return;
        }
        if (req == REQ_BACKUP) {
            try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
                out.write(Backup.export(this).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                toast("Záloha uložena");
            } catch (Exception e) {
                toast("Zálohu se nepovedlo uložit");
            }
        } else if (req == REQ_RESTORE) {
            new AlertDialog.Builder(this)
                    .setTitle("Obnovit ze zálohy?")
                    .setMessage("Nastavení se nahradí zálohou, oblíbené se přidají k současným. Aplikace se pak spustí znovu.")
                    .setPositiveButton("Obnovit", (d, w) -> {
                        try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                            byte[] buf = new byte[16384];
                            int n;
                            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                            Backup.restore(this, bo.toString("UTF-8"));
                            restartApp();
                        } catch (Exception e) {
                            toast("Obnova se nepovedla: " + e.getMessage());
                        }
                    })
                    .setNegativeButton("Zrušit", null)
                    .show();
        }
    }

    /** Nová nastavení se načtou až v novém procesu. */
    private void restartApp() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(launch);
        }
        Runtime.getRuntime().exit(0);
    }

    // ------------------------------------------------------------------ výchozí prohlížeč

    @SuppressWarnings("WrongConstant")
    private void askDefaultBrowser() {
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager rm = getSystemService(RoleManager.class);
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_BROWSER)) {
                if (rm.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                    toast("PNet už je výchozí prohlížeč");
                    return;
                }
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_BROWSER), 1);
                return;
            }
        }
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    // ------------------------------------------------------------------ stavební prvky (jako v Pekey)

    private interface OnBool {
        void set(boolean v);
    }

    private interface OnInt {
        void set(int v);
    }

    private interface OnStr {
        void set(String v);
    }

    private void put(String key, boolean v) {
        prefs.edit().putBoolean(key, v).apply();
    }

    private LinearLayout.LayoutParams params(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        return Ui.round(color, dp(radiusDp));
    }

    private GradientDrawable edged(int color, int radiusDp) {
        return Ui.edged(this, color, dp(radiusDp));
    }

    /** Karta s nadpisem; vrací obsah karty. */
    private LinearLayout card(String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(edged(Ui.RAL7021, 20));
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        c.setLayoutParams(params(16));
        TextView t = Ui.text(this, title, 17, Ui.TEXT);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        c.addView(t);
        root.addView(c);
        return c;
    }

    private void note(LinearLayout parent, String text) {
        TextView t = Ui.text(this, text, 13, Ui.TEXT_DIM);
        t.setLayoutParams(params(4));
        parent.addView(t);
    }

    private void label(LinearLayout parent, String text) {
        TextView t = Ui.text(this, text, 15, Ui.TEXT);
        t.setLayoutParams(params(12));
        parent.addView(t);
    }

    private TextView button(LinearLayout parent, String text, boolean primary, Runnable onClick) {
        TextView b = Ui.text(this, text, 15, Ui.TEXT);
        b.setGravity(Gravity.CENTER);
        b.setBackground(edged(Ui.RAL7015, 14));
        if (primary) b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setPadding(dp(16), dp(13), dp(16), dp(13));
        b.setClickable(true);
        b.setLayoutParams(params(8));
        b.setOnClickListener(v -> onClick.run());
        parent.addView(b);
        return b;
    }

    private Switch toggle(LinearLayout parent, String text, boolean checked, OnBool onChange) {
        int[][] states = {{android.R.attr.state_checked}, {}};
        Switch sw = new Switch(this);
        sw.setText(text);
        sw.setTextSize(15);
        sw.setTextColor(Ui.TEXT);
        sw.setChecked(checked);
        sw.setThumbTintList(new ColorStateList(states, new int[]{Ui.TEXT, Ui.SWITCH_OFF_THUMB}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{0xFF9EA3A8, Ui.SWITCH_OFF_TRACK}));
        sw.setLayoutParams(params(8));
        sw.setPadding(0, dp(6), 0, dp(6));
        if (onChange != null) sw.setOnCheckedChangeListener((b, v) -> onChange.set(v));
        parent.addView(sw);
        return sw;
    }

    /** Volba z několika možností jako řada „čipů“. */
    private void chips(LinearLayout parent, String title, List<String[]> options, String current, OnStr onChange) {
        if (title != null) label(parent, title);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        List<TextView> views = new ArrayList<>();
        final String[] selected = {current};
        boolean found = false;
        for (String[] o : options) if (o[0].equals(current)) found = true;
        if (!found) selected[0] = options.get(0)[0];
        Runnable paint = () -> {
            for (TextView v : views) {
                boolean on = v.getTag().equals(selected[0]);
                v.setBackground(on ? edged(Ui.RAL7015, 18) : rounded(0xFF3A3E41, 18));
            }
        };
        for (String[] o : options) {
            TextView chip = Ui.text(this, o[1], 14, Ui.TEXT);
            chip.setTag(o[0]);
            chip.setGravity(Gravity.CENTER);
            chip.setMinWidth(dp(44));
            chip.setPadding(dp(14), dp(9), dp(14), dp(9));
            chip.setClickable(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(8));
            chip.setOnClickListener(v -> {
                selected[0] = o[0];
                paint.run();
                onChange.set(o[0]);
            });
            views.add(chip);
            row.addView(chip, lp);
        }
        paint.run();
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setLayoutParams(params(8));
        hs.addView(row);
        parent.addView(hs);
    }

    /** Popisek s hodnotou a posuvník. */
    private void slider(LinearLayout parent, String label, int from, int to, int step, int value, String unit, OnInt onChange) {
        TextView caption = Ui.text(this, "", 15, Ui.TEXT);
        caption.setLayoutParams(params(12));
        caption.setText(label + ": " + value + " " + unit);
        int steps = (to - from) / step;
        SeekBar bar = new SeekBar(this);
        bar.setMax(steps);
        bar.setProgress(Math.max(0, Math.min(steps, (value - from) / step)));
        bar.setProgressTintList(ColorStateList.valueOf(Ui.TEXT));
        bar.setThumbTintList(ColorStateList.valueOf(Ui.TEXT));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                int v = from + p * step;
                caption.setText(label + ": " + v + " " + unit);
                if (fromUser) onChange.set(v);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
            }
        });
        parent.addView(caption);
        parent.addView(bar);
    }

    private void confirm(String msg, Runnable yes) {
        new AlertDialog.Builder(this)
                .setMessage(msg)
                .setPositiveButton("Smazat", (d, w) -> yes.run())
                .setNegativeButton("Zrušit", null)
                .show();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return Ui.dp(this, v);
    }
}
