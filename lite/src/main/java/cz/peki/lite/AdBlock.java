package cz.peki.lite;

import android.content.Context;
import android.net.Uri;
import android.webkit.WebResourceResponse;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/**
 * Blokování reklam podle domén: vestavěný seznam (assets/adhosts.txt) + vlastní seznam
 * ve formátu hosts nebo „jedna doména na řádek“. Blokuje doménu i všechny její subdomény.
 */
final class AdBlock {
    private static AdBlock instance;
    private final Set<String> hosts = new HashSet<>();
    private final Context ctx;
    int blocked;

    static synchronized AdBlock get(Context c) {
        if (instance == null) instance = new AdBlock(c.getApplicationContext());
        return instance;
    }

    private AdBlock(Context c) {
        ctx = c;
        reload();
    }

    File userFile() {
        return new File(ctx.getFilesDir(), "hosts.txt");
    }

    synchronized void reload() {
        hosts.clear();
        try (InputStream in = ctx.getAssets().open("adhosts.txt")) {
            read(in);
        } catch (Exception ignored) {
        }
        File f = userFile();
        if (f.exists()) {
            try (InputStream in = new FileInputStream(f)) {
                read(in);
            } catch (Exception ignored) {
            }
        }
    }

    int size() {
        return hosts.size();
    }

    private void read(InputStream in) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        while ((line = r.readLine()) != null) {
            int hash = line.indexOf('#');
            if (hash >= 0) line = line.substring(0, hash);
            line = line.trim();
            if (line.isEmpty()) continue;
            String[] parts = line.split("\\s+");
            // „0.0.0.0 domena“ / „127.0.0.1 domena“ nebo jen „domena“; ||domena^ (Adblock) taky
            String d = parts.length > 1 ? parts[1] : parts[0];
            if (d.startsWith("||")) d = d.substring(2);
            int caret = d.indexOf('^');
            if (caret >= 0) d = d.substring(0, caret);
            d = d.toLowerCase();
            if (d.equals("localhost") || d.equals("0.0.0.0") || !d.contains(".") || d.contains("/") || d.contains("*")) continue;
            hosts.add(d);
        }
    }

    synchronized boolean isAd(String host) {
        if (host == null) return false;
        String h = host.toLowerCase();
        while (true) {
            if (hosts.contains(h)) return true;
            int dot = h.indexOf('.');
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false;
            h = h.substring(dot + 1);
        }
    }

    /** Prázdná odpověď pro zablokovaný požadavek. */
    static WebResourceResponse empty() {
        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
    }

    /**
     * Proč se požadavek blokuje (pravidlo / doména), jinak null (načte se normálně).
     * Nejdřív vestavěný / vlastní seznam domén, pak filtry uBlocku (EasyList …), jsou-li stažené.
     */
    String check(Uri url, Uri page, java.util.Map<String, String> headers) {
        String host = url.getHost();
        if (host == null) return null;
        String pageHost = page == null ? null : page.getHost();
        Filters.Engine e = Filters.get(ctx).engine();
        if (e != null && page != null && e.pageAllowed(page.toString())) return null;
        String why = null;
        // web sám na reklamní doméně (otevřel jsi ho schválně) se podle seznamu domén neblokuje
        if (!host.equals(pageHost) && isAd(host)) why = "seznam domén: " + host;
        if (why == null && e != null) {
            String s = url.getScheme();
            if ("http".equals(s) || "https".equals(s) || "ws".equals(s) || "wss".equals(s)) {
                why = e.why(url.toString(), host, pageHost == null ? null : pageHost.toLowerCase(java.util.Locale.ROOT),
                        Filters.requestType(url, headers));
            }
        }
        if (why == null) return null;
        blocked++;
        return why;
    }
}
