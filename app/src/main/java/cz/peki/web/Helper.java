package cz.peki.web;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONObject;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.WebExtension;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Vestavěné rozšíření PNetu (assets/pbhelper): blokování reklam, obraz v obraze, schovávání prvků, ikony webů, reklamy na X. Aplikace s ním mluví přes native messaging „pbrowser“:
 * se stránkou v každém panelu zvlášť (příkazy), s pozadím jedním spojením (ikony webů).
 */
final class Helper {
    static final String ID = "pbrowser@peki.cz";
    private static final String URI = "resource://android/assets/pbhelper/";
    private static final String APP = "pbrowser";

    interface Result {
        void done(Object value);
    }

    private static Helper instance;

    static synchronized Helper get(Context c) {
        if (instance == null) instance = new Helper(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Map<Integer, Result> pending = new HashMap<>();
    private int nextId = 1;
    private WebExtension ext;
    private String error;
    /** Spojení se stránkou v panelu (vzniká při každém načtení stránky). */
    private final Map<GeckoSession, WebExtension.Port> ports = new HashMap<>();
    /** Spojení s pozadím pomocníka (blokování reklam). */
    private WebExtension.Port bgPort;
    /** Panely, které vznikly dřív, než se rozšíření načetlo. */
    private final Set<GeckoSession> waiting = new HashSet<>();

    private Helper(Context c) {
        ctx = c;
    }

    void start(GeckoRuntime runtime) {
        runtime.getWebExtensionController().ensureBuiltIn(URI, ID).accept(e -> {
            if (e == null) return;
            ext = e;
            // pozadí: ikony webů, blokování reklam
            e.setMessageDelegate(new WebExtension.MessageDelegate() {
                @Override
                public void onConnect(WebExtension.Port p) {
                    bgPort = p;
                    p.setDelegate(portDelegate);
                }
            }, APP);
            // i v anonymních panelech (obraz v obraze); ikony se tam neukládají
            runtime.getWebExtensionController().setAllowedInPrivateBrowsing(e, true);
            for (GeckoSession s : waiting) attach(s);
            waiting.clear();
        }, e -> error = String.valueOf(e));
    }

    /** Proč se pomocník nenačetl (nebo null). */
    String error() {
        return error;
    }

    /** Panel bude přijímat spojení ze svých stránek. Volat hned po vytvoření session. */
    void attach(GeckoSession s) {
        if (ext == null) {
            waiting.add(s);
            return;
        }
        s.getWebExtensionController().setMessageDelegate(ext, new WebExtension.MessageDelegate() {
            @Override
            public void onConnect(WebExtension.Port p) {
                ports.put(s, p);
                p.setDelegate(portDelegate);
            }
        }, APP);
    }

    void detach(GeckoSession s) {
        waiting.remove(s);
        ports.remove(s);
    }

    private final WebExtension.PortDelegate portDelegate = new WebExtension.PortDelegate() {
        @Override
        public void onPortMessage(Object message, WebExtension.Port p) {
            if (!(message instanceof JSONObject)) return;
            JSONObject m = (JSONObject) message;
            if ("icon".equals(m.optString("event"))) {
                saveIcon(m.optString("host"), m.optString("data"));
                return;
            }
            if ("rules".equals(m.optString("event"))) {
                // stránka se načetla – pošli jí schované prvky pro její web
                java.util.List<String> sel = Prefs.hiddenFor(ctx, m.optString("host"));
                if (sel.isEmpty()) return;
                JSONObject r = new JSONObject();
                try {
                    r.put("cmd", "hide");
                    r.put("selectors", new org.json.JSONArray(sel));
                } catch (Exception ignored) {
                }
                p.postMessage(r);
                return;
            }
            if ("hello".equals(m.optString("event"))) {
                // pozadí (znovu) běží – pošli mu filtry, pokud je ještě nemá
                AdFilters.get(ctx).connected(msg -> {
                    if (bgPort != p) return false;
                    p.postMessage(msg);
                    return true;
                }, m.optInt("have"));
                return;
            }
            if ("built".equals(m.optString("event"))) {
                AdFilters.get(ctx).built(m);
                return;
            }
            if ("block".equals(m.optString("event"))) {
                Prefs.addHidden(ctx, m.optString("host"), m.optString("selector"));
                return;
            }
            int id = m.optInt("id", -1);
            Result r = pending.remove(id);
            if (r != null) r.done(m.opt("result"));
        }

        @Override
        public void onDisconnect(WebExtension.Port p) {
            ports.values().remove(p);
            if (p == bgPort) {
                bgPort = null;
                AdFilters.get(ctx).disconnected();
            }
        }
    };

    /** Dotaz na pozadí pomocníka (statistika blokování). Výsledek null = neodpovědělo. */
    void backgroundRequest(JSONObject msg, Result done) {
        if (bgPort == null) {
            done.done(null);
            return;
        }
        int id = nextId++;
        try {
            msg.put("id", id);
        } catch (Exception ignored) {
        }
        pending.put(id, done);
        bgPort.postMessage(msg);
        main.postDelayed(() -> {
            Result r = pending.remove(id);
            if (r != null) r.done(null);
        }, 5000);
    }

    /** Příkaz pro stránku v panelu (pip, pick). Výsledek null = stránka neodpověděla. */
    void request(GeckoSession s, JSONObject msg, Result done) {
        WebExtension.Port port = s == null ? null : ports.get(s);
        if (port == null) {
            JSONObject err = new JSONObject();
            try {
                err.put("error", error != null ? "vestavěné rozšíření se nenačetlo: " + error
                        : "stránka ještě není připojená – zkus to za chvíli nebo ji obnov");
            } catch (Exception ignored) {
            }
            done.done(err);
            return;
        }
        int id = nextId++;
        try {
            msg.put("id", id);
        } catch (Exception ignored) {
        }
        pending.put(id, done);
        port.postMessage(msg);
        // kdyby stránka neodpověděla
        main.postDelayed(() -> {
            Result r = pending.remove(id);
            if (r != null) r.done(null);
        }, 10000);
    }

    void request(GeckoSession s, String cmd, Result done) {
        JSONObject m = new JSONObject();
        try {
            m.put("cmd", cmd);
        } catch (Exception ignored) {
        }
        request(s, m, done);
    }

    /** Chybová zpráva z výsledku (nebo null). */
    static String errorOf(Object r) {
        if (r instanceof JSONObject && ((JSONObject) r).has("error")) return ((JSONObject) r).optString("error");
        return null;
    }

    private void saveIcon(String host, String dataUrl) {
        if (host == null || host.isEmpty() || dataUrl == null) return;
        int comma = dataUrl.indexOf(',');
        if (comma < 0) return;
        String b64 = dataUrl.substring(comma + 1);
        io.execute(() -> {
            try {
                byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                Bitmap b = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (b != null) Bookmarks.get(ctx).saveIcon(host, b);
            } catch (Exception ignored) {
            }
        });
    }
}
