package cz.peki.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebExtensionController;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;

/**
 * Rozšíření jako ve Firefoxu: instalace z podepsaného .xpi (addons.mozilla.org).
 * uBlock Origin je přibalený a nainstaluje se při prvním spuštění.
 */
final class Addons {
    static final String UBO_ID = "uBlock0@raymondhill.net";
    private static final String UBO_ASSET = "ublock_origin.xpi";

    /** Obrazovka, nad kterou se ukáže dotaz na instalaci. */
    private static WeakReference<Activity> top = new WeakReference<>(null);
    /** Přibalený uBO se instaluje bez dotazu. */
    private static boolean autoAllow;

    private Addons() {
    }

    static void setTop(Activity a) {
        top = new WeakReference<>(a);
        Gecko.runtime(a).getWebExtensionController().setPromptDelegate(prompt);
    }

    static String name(WebExtension e) {
        return e.metaData.name != null ? e.metaData.name : e.id;
    }

    static String describe(Throwable e) {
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
        return String.valueOf(e != null ? e.getMessage() : null);
    }

    /** uBO z přibaleného souboru – jen poprvé (když ho pak odebereš, nevrací se). */
    static void installBundledUbo(Context c, Runnable done) {
        SharedPreferences p = c.getSharedPreferences("gecko", Context.MODE_PRIVATE);
        if (p.getBoolean("ubo_offered", false)) return;
        File f = new File(c.getCacheDir(), UBO_ASSET);
        try (InputStream in = c.getAssets().open(UBO_ASSET)) {
            copy(in, f);
        } catch (IOException e) {
            return;
        }
        autoAllow = true;
        install(c, f, ext -> {
            p.edit().putBoolean("ubo_offered", true).apply();
            if (done != null) done.run();
        });
    }

    interface Installed {
        void done(WebExtension ext);
    }

    static void install(Context c, File f, Installed done) {
        Context app = c.getApplicationContext();
        Gecko.runtime(c).getWebExtensionController().install(Uri.fromFile(f).toString()).accept(ext -> {
            autoAllow = false;
            f.delete();
            if (ext == null) return;
            Toast.makeText(app, "Nainstalováno: " + name(ext), Toast.LENGTH_SHORT).show();
            if (done != null) done.done(ext);
        }, e -> {
            autoAllow = false;
            f.delete();
            Toast.makeText(app, "Rozšíření se nenainstalovalo: " + describe(e), Toast.LENGTH_LONG).show();
        });
    }

    /** Odkaz na .xpi (tlačítko „Přidat do Firefoxu“ na addons.mozilla.org) – Gecko ho stáhne a nainstaluje. */
    static void installUrl(Context c, String url, Installed done) {
        Context app = c.getApplicationContext();
        autoAllow = false;
        Gecko.runtime(c).getWebExtensionController().install(url).accept(ext -> {
            if (ext == null) return;
            Toast.makeText(app, "Nainstalováno: " + name(ext), Toast.LENGTH_SHORT).show();
            if (done != null) done.done(ext);
        }, e -> Toast.makeText(app, "Rozšíření se nenainstalovalo: " + describe(e), Toast.LENGTH_LONG).show());
    }

    /** Soubor vybraný uživatelem (content://) → dočasná kopie → instalace. */
    static void installUri(Activity a, Uri uri, Installed done) {
        File f = new File(a.getCacheDir(), "import-" + System.currentTimeMillis() + ".xpi");
        try (InputStream in = a.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("soubor nejde otevřít");
            copy(in, f);
        } catch (IOException e) {
            Toast.makeText(a, "Soubor se nenačetl: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        autoAllow = false;
        install(a, f, done);
    }

    /** Dotaz na oprávnění při instalaci. */
    private static final WebExtensionController.PromptDelegate prompt = new WebExtensionController.PromptDelegate() {
        @Override
        public GeckoResult<WebExtension.PermissionPromptResponse> onInstallPromptRequest(
                WebExtension ext, String[] permissions, String[] origins, String[] dataCollection) {
            if (autoAllow) {
                return GeckoResult.fromValue(new WebExtension.PermissionPromptResponse(true, true, false));
            }
            Activity a = top.get();
            if (a == null || a.isFinishing()) {
                return GeckoResult.fromValue(new WebExtension.PermissionPromptResponse(false, false, false));
            }
            GeckoResult<WebExtension.PermissionPromptResponse> res = new GeckoResult<>();
            StringBuilder msg = new StringBuilder();
            if (ext.metaData.description != null) msg.append(ext.metaData.description).append("\n\n");
            msg.append("Verze ").append(ext.metaData.version);
            if (ext.metaData.creatorName != null) msg.append(" · ").append(ext.metaData.creatorName);
            if (permissions.length > 0) msg.append("\n\nOprávnění: ").append(String.join(", ", permissions));
            if (origins.length > 0) msg.append("\n\nWeby: ").append(String.join(", ", origins));
            if (dataCollection.length > 0) msg.append("\n\nSběr dat: ").append(String.join(", ", dataCollection));

            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(Ui.dp(a, 22), Ui.dp(a, 8), Ui.dp(a, 22), 0);
            TextView tv = Ui.text(a, msg.toString(), 14, Ui.TEXT_DIM);
            box.addView(tv);
            CheckBox priv = new CheckBox(a);
            priv.setText("Povolit i v anonymních panelech");
            priv.setTextColor(Ui.TEXT);
            box.addView(priv);
            final boolean[] ok = {false};
            new AlertDialog.Builder(a)
                    .setTitle("Nainstalovat " + name(ext) + "?")
                    .setView(box)
                    .setPositiveButton("Instalovat", (d, w) -> ok[0] = true)
                    .setNegativeButton("Zrušit", null)
                    .setOnDismissListener(x -> res.complete(new WebExtension.PermissionPromptResponse(ok[0], ok[0] && priv.isChecked(), false)))
                    .show();
            return res;
        }
    };

    static void copy(InputStream in, File to) throws IOException {
        try (OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
}
