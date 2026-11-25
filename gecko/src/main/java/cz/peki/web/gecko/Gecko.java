package cz.peki.web.gecko;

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
     * (telemetrie, Remote Settings, Safe Browsing, detekce portálu, DoH, přednačítání, GMP pluginy, push).
     * Filtry si stahuje jen uBO, stejně jako dřív PBrowser.
     */
    private static final String CONFIG = String.join("\n",
            "prefs:",
            // telemetrie a hlášení
            "  toolkit.telemetry.enabled: false",
            "  toolkit.telemetry.unified: false",
            "  toolkit.telemetry.archive.enabled: false",
            "  toolkit.telemetry.server: \"data:,\"",
            "  datareporting.healthreport.uploadEnabled: false",
            "  datareporting.policy.dataSubmissionEnabled: false",
            "  browser.crashReports.unsubmittedCheck.enabled: false",
            // Remote Settings (seznamy, blocklisty, CRLite… ze serverů Mozilly)
            "  services.settings.server: \"data:,\"",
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
            // DNS přes HTTPS vypnuto (jde přes systém jako dřív)
            "  network.trr.mode: 5",
            // přednačítání a spekulativní spojení
            "  network.prefetch-next: false",
            "  network.dns.disablePrefetch: true",
            "  network.predictor.enabled: false",
            "  network.http.speculative-parallel-limit: 0",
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
            "");

    static synchronized GeckoRuntime runtime(Context c) {
        if (runtime != null) return runtime;
        Context app = c.getApplicationContext();
        File cfg = new File(app.getFilesDir(), "geckoview-config.yaml");
        try (FileOutputStream out = new FileOutputStream(cfg)) {
            out.write(CONFIG.getBytes(StandardCharsets.UTF_8));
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
                        // cookies třetích stran jen izolované pro každý web
                        .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
                        .build())
                .build();
        runtime = GeckoRuntime.create(app, settings);
        return runtime;
    }

    private Gecko() {
    }
}
