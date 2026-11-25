package cz.peki.web;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONObject;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.WebExtension;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Vestavěné rozšíření PBrowseru (assets/pbhelper): čtečka, hledání videí, obraz v obraze, ikony webů,
 * videa a reklamy na X. Aplikace s ním mluví přes native messaging (port „pbrowser“).
 */
final class Helper {
    static final String ID = "pbrowser@peki.cz";
    private static final String URI = "resource://android/assets/pbhelper/";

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
    private WebExtension.Port port;
    private String error;

    private Helper(Context c) {
        ctx = c;
    }

    void start(GeckoRuntime runtime) {
        runtime.getWebExtensionController().ensureBuiltIn(URI, ID).accept(ext -> {
            if (ext == null) return;
            ext.setMessageDelegate(new WebExtension.MessageDelegate() {
                @Override
                public void onConnect(WebExtension.Port p) {
                    port = p;
                    p.setDelegate(portDelegate);
                }
            }, "pbrowser");
            // i v anonymních panelech (čtečka, videa); ikony se tam neukládají
            runtime.getWebExtensionController().setAllowedInPrivateBrowsing(ext, true);
        }, e -> error = String.valueOf(e));
    }

    /** Proč se pomocník nenačetl (nebo null). */
    String error() {
        return error;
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
            int id = m.optInt("id", -1);
            Result r = pending.remove(id);
            if (r != null) r.done(m.opt("result"));
        }

        @Override
        public void onDisconnect(WebExtension.Port p) {
            if (port == p) port = null;
            for (Result r : pending.values()) r.done(null);
            pending.clear();
        }
    };

    /** Příkaz pro stránku v aktivním panelu (reader, videos, videoAt, pip). */
    void request(JSONObject msg, Result done) {
        if (port == null) {
            done.done(null);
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
        }, 8000);
    }

    void request(String cmd, Result done) {
        JSONObject m = new JSONObject();
        try {
            m.put("cmd", cmd);
        } catch (Exception ignored) {
        }
        request(m, done);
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
