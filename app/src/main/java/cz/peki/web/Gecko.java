package cz.peki.web;

import android.content.Context;

import org.mozilla.geckoview.ContentBlocking;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Jediný GeckoRuntime v procesu a nastavení, které vypíná všechno, co by samo volalo Mozillu. */
final class Gecko {
    private static GeckoRuntime runtime;

    /**
     * Předvolby Gecka. Cíl: prohlížeč nekomunikuje s ničím, co sám neotevřeš
     * (telemetrie, Remote Settings, Safe Browsing, detekce portálu, DoH, GMP pluginy, push).
     * Přednačítání je zapnuté – týká se jen webů, které otevíráš, a odkazů na nich.
     */
    private static String config(Context c) {
        return String.join("\n",
                "prefs:",
                // telemetrie a hlášení
                "  toolkit.telemetry.enabled: false",
                "  toolkit.telemetry.unified: false",
                "  toolkit.telemetry.archive.enabled: false",
                "  toolkit.telemetry.server: \"data:,\"",
                "  datareporting.healthreport.uploadEnabled: false",
                "  datareporting.policy.dataSubmissionEnabled: false",
                "  browser.crashReports.unsubmittedCheck.enabled: false",
                // Remote Settings (server Mozilly) zůstává jen kvůli překladům: jazykové modely se stáhnou
                // při prvním překladu z daného jazyka. Ostatní, co přes něj jde, je vypnuté níž.
                "  security.remote_settings.crlite_filters.enabled: false",
                "  security.remote_settings.intermediates.enabled: false",
                "  extensions.blocklist.enabled: false",
                // Safe Browsing (Google)
                "  browser.safebrowsing.malware.enabled: false",
                "  browser.safebrowsing.phishing.enabled: false",
                "  browser.safebrowsing.downloads.enabled: false",
                "  browser.safebrowsing.downloads.remote.enabled: false",
                "  browser.safebrowsing.provider.google4.updateURL: \"\"",
                "  browser.safebrowsing.provider.google.updateURL: \"\"",
                "  browser.safebrowsing.provider.mozilla.updateURL: \"\"",
                // kontrola připojení a captive portálu
                "  network.connectivity-service.enabled: false",
                "  network.captive-portal-service.enabled: false",
                "  captivedetect.canonicalURL: \"\"",
                // DNS přes HTTPS vypnuto (jde přes systém)
                "  network.trr.mode: 5",
                // chytré přednačítání: Gecko se v telefonu učí, co weby načítají, a připraví si spojení
                // a zdroje dopředu; předem zjistí adresy odkazů a otevře spojení při dotyku odkazu.
                // Data o webech zůstávají v telefonu (smažou se s mezipamětí).
                "  network.predictor.enabled: true",
                "  network.predictor.enable-prefetch: true",
                "  network.predictor.enable-hover-on-ssl: true",
                "  network.prefetch-next: true",
                "  network.dns.disablePrefetch: false",
                "  network.dns.disablePrefetchFromHTTPS: false",
                "  network.http.speculative-parallel-limit: 6",
                "  browser.places.speculativeConnect.enabled: false",
                // aktualizace rozšíření a doplňků z AMO
                "  extensions.update.enabled: false",
                "  extensions.getAddons.cache.enabled: false",
                "  extensions.systemAddon.update.enabled: false",
                "  extensions.systemAddon.update.url: \"\"",
                // stahování kodeků/pluginů (OpenH264, Widevine)
                "  media.gmp-manager.url: \"data:,\"",
                "  media.gmp-provider.enabled: false",
                // push, region, poloha
                "  dom.push.enabled: false",
                "  dom.push.connection.enabled: false",
                "  dom.push.serverURL: \"\"",
                "  browser.region.network.url: \"\"",
                "  browser.region.update.enabled: false",
                "  geo.provider.network.url: \"\"",
                // překlady stránek v telefonu (Firefox Translations); nabídka jen v menu, nic samo nevyskakuje
                "  browser.translations.enable: true",
                "  browser.translations.automaticallyPopup: false",
                // obraz v obraze z menu: video na celou obrazovku i bez klepnutí do stránky
                "  full-screen-api.allow-trusted-requests-only: false",
                // vyskakovací okna bez klepnutí (Nastavení → Obsah; projeví se po spuštění)
                "  dom.disable_open_during_load: " + !Prefs.popups(c),
                "");
    }

    static synchronized GeckoRuntime runtime(Context c) {
        if (runtime != null) return runtime;
        Context app = c.getApplicationContext();
        File cfg = new File(app.getFilesDir(), "geckoview-config.yaml");
        try (FileOutputStream out = new FileOutputStream(cfg)) {
            out.write(config(app).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
        GeckoRuntimeSettings settings = new GeckoRuntimeSettings.Builder()
                .configFilePath(cfg.getAbsolutePath())
                .remoteDebuggingEnabled(false)
                .consoleOutput(false)
                .aboutConfigEnabled(true)
                .contentBlocking(new ContentBlocking.Settings.Builder()
                        // blokování obstarává uBO, vestavěná ochrana Firefoxu by potřebovala seznamy z Mozilly
                        .safeBrowsing(ContentBlocking.SafeBrowsing.NONE)
                        .antiTracking(ContentBlocking.AntiTracking.NONE)
                        .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.NONE)
                        .cookieBehavior(cookieBehavior(app))
                        .build())
                .build();
        runtime = GeckoRuntime.create(app, settings);
        apply(app);
        return runtime;
    }

    private static int cookieBehavior(Context c) {
        // vypnuto: cookies třetích stran vůbec; zapnuto: povolené, ale oddělené pro každý web
        return Prefs.thirdPartyCookies(c)
                ? ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS
                : ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY;
    }

    /** Nastavení, která jdou změnit za běhu (po návratu z Nastavení). */
    static void apply(Context c) {
        if (runtime == null) return;
        GeckoRuntimeSettings s = runtime.getSettings();
        s.setJavaScriptEnabled(Prefs.javascript(c));
        s.getContentBlocking().setCookieBehavior(cookieBehavior(c));
    }

    /** Velikost písma (Gecko ji má pro celý prohlížeč – nastavuje se podle webu v aktuálním panelu). */
    static void zoom(int percent) {
        if (runtime == null) return;
        float f = percent / 100f;
        try {
            if (Math.abs(runtime.getSettings().getFontSizeFactor() - f) > 0.001f) runtime.getSettings().setFontSizeFactor(f);
        } catch (Exception ignored) {
            // při zapnutém automatickém přizpůsobení písma ho Gecko nastavit nedovolí
        }
    }

    private Gecko() {
    }
}
