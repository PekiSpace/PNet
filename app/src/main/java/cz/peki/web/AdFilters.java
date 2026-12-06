package cz.peki.web;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Blokování reklam a sledování jako v PNet Lite: seznamy filtrů uBlocku (EasyList, EasyPrivacy, uBlock filters,
 * EasyList Czech/Slovak), vestavěný seznam domén (assets/adhosts.txt) a vlastní seznam ve formátu hosts.
 * Aplikace seznamy stahuje jednou denně (jen ze serverů seznamů, nic se neodesílá) a předá je vestavěnému
 * pomocníkovi (assets/pbhelper/filters.js), který požadavky blokuje a prvky schovává.
 * Nastavení po webech (vypnuté blokování, povolené domény) je v předvolbách „adsites“.
 */
final class AdFilters {
    static final String[][] LISTS = {
            {"easylist", "EasyList", "https://easylist.to/easylist/easylist.txt",
                    "https://raw.githubusercontent.com/easylist/easylist/gh-pages/easylist.txt"},
            {"easyprivacy", "EasyPrivacy", "https://easylist.to/easylist/easyprivacy.txt",
                    "https://raw.githubusercontent.com/easylist/easylist/gh-pages/easyprivacy.txt"},
            {"ubo", "uBlock filters", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt",
                    "https://ublockorigin.github.io/uAssets/filters/filters.txt"},
            {"czsk", "EasyList Czech/Slovak", "https://raw.githubusercontent.com/tomasko126/easylistczechandslovak/master/filters.txt",
                    "https://raw.githubusercontent.com/tomasko126/easylistczechandslovak/master/filters.txt"},
    };
    private static final long DAY = 24L * 60 * 60 * 1000;

    interface Sender {
        /** Pošle zprávu pozadí pomocníka; false = pomocník není připojený. */
        boolean send(JSONObject m);
    }

    private static AdFilters instance;
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean busy;
    volatile String status = "";
    private Sender sender;
    /** Verze seznamů, které má pomocník načtené (0 = žádné). */
    private int sentVersion;
    private boolean sending;
    /** Pravidel celkem po posledním načtení v pomocníkovi. */
    int netCount, cosCount;
    long buildMs;

    static synchronized AdFilters get(Context c) {
        if (instance == null) instance = new AdFilters(c.getApplicationContext());
        return instance;
    }

    private AdFilters(Context c) {
        ctx = c;
    }

    private SharedPreferences prefs() {
        return ctx.getSharedPreferences("filters", Context.MODE_PRIVATE);
    }

    static SharedPreferences sites(Context c) {
        return c.getSharedPreferences("adsites", Context.MODE_PRIVATE);
    }

    File file(String id) {
        File d = new File(ctx.getFilesDir(), "filters");
        d.mkdirs();
        return new File(d, id + ".txt");
    }

    File userFile() {
        return new File(ctx.getFilesDir(), "hosts.txt");
    }

    long updated(String id) {
        return prefs().getLong("checked:" + id, 0);
    }

    int rules(String id) {
        return prefs().getInt("rules:" + id, 0);
    }

    /** Verze stažených seznamů – zvedá se s každým novým stažením. */
    private int version() {
        return prefs().getInt("version", 1);
    }

    boolean busy() {
        return busy;
    }

    // ------------------------------------------------------------------ spojení s pomocníkem

    /** Pozadí pomocníka se připojilo (have = verze seznamů, které už má). Volá se na hlavním vlákně. */
    void connected(Sender s, int have) {
        sender = s;
        sentVersion = have;
        sendConfig();
        sendHosts();
        if (have != version()) sendLists();
    }

    void disconnected() {
        sender = null;
    }

    /** Pomocník načetl seznamy. */
    void built(JSONObject m) {
        sentVersion = m.optInt("version");
        netCount = m.optInt("net");
        cosCount = m.optInt("cos");
        buildMs = m.optLong("ms");
        JSONObject counts = m.optJSONObject("counts");
        if (counts != null) {
            SharedPreferences.Editor ed = prefs().edit();
            for (String[] l : LISTS) if (counts.has(l[0])) ed.putInt("rules:" + l[0], counts.optInt(l[0]));
            ed.apply();
        }
    }

    boolean ready() {
        return sentVersion != 0 && sentVersion == version();
    }

    /** Zapnutí, weby s vypnutým blokováním a povolené domény – po každé změně. */
    void sendConfig() {
        if (sender == null) return;
        try {
            JSONObject m = new JSONObject();
            m.put("cmd", "config");
            m.put("enabled", Prefs.adblock(ctx));
            JSONArray off = new JSONArray();
            JSONObject allow = new JSONObject();
            for (Map.Entry<String, ?> e : sites(ctx).getAll().entrySet()) {
                String k = e.getKey();
                if (k.startsWith("off:") && Boolean.TRUE.equals(e.getValue())) off.put(k.substring(4));
                else if (k.startsWith("allow:")) {
                    JSONArray a = new JSONArray();
                    for (String d : String.valueOf(e.getValue()).split("\n")) if (!d.trim().isEmpty()) a.put(d.trim());
                    allow.put(k.substring(6), a);
                }
            }
            m.put("noBlock", off);
            m.put("allow", allow);
            sender.send(m);
        } catch (Exception ignored) {
        }
    }

    /** Vestavěný seznam domén + vlastní hosts. */
    void sendHosts() {
        if (sender == null) return;
        Sender s = sender;
        new Thread(() -> {
            StringBuilder b = new StringBuilder();
            try (InputStream in = ctx.getAssets().open("adhosts.txt")) {
                b.append(read(in)).append('\n');
            } catch (Exception ignored) {
            }
            File f = userFile();
            if (f.exists()) {
                try (InputStream in = new FileInputStream(f)) {
                    b.append(read(in));
                } catch (Exception ignored) {
                }
            }
            main.post(() -> {
                try {
                    JSONObject m = new JSONObject();
                    m.put("cmd", "hosts");
                    m.put("text", b.toString());
                    s.send(m);
                } catch (Exception ignored) {
                }
            });
        }, "adhosts").start();
    }

    /** Stažené seznamy pomocníkovi (každý zvlášť), pak pokyn k načtení. */
    private void sendLists() {
        if (sender == null || sending) return;
        Sender s = sender;
        int v = version();
        sending = true;
        new Thread(() -> {
            List<String[]> texts = new ArrayList<>();
            for (String[] l : LISTS) {
                File f = file(l[0]);
                if (!f.exists()) continue;
                try (InputStream in = new FileInputStream(f)) {
                    texts.add(new String[]{l[0], read(in)});
                } catch (Exception ignored) {
                }
            }
            main.post(() -> {
                sending = false;
                if (texts.isEmpty() || sender != s) return;
                try {
                    for (String[] t : texts) {
                        JSONObject m = new JSONObject();
                        m.put("cmd", "list");
                        m.put("id", t[0]);
                        m.put("text", t[1]);
                        if (!s.send(m)) return;
                    }
                    JSONObject b = new JSONObject();
                    b.put("cmd", "build");
                    b.put("version", v);
                    s.send(b);
                } catch (Exception ignored) {
                }
            });
        }, "adlists").start();
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }

    // ------------------------------------------------------------------ stahování

    /** Při spuštění: když jsou seznamy starší než den (nebo chybí), stáhnout nové. */
    void start() {
        if (busy) return;
        boolean due = false;
        for (String[] l : LISTS) if (!file(l[0]).exists() || System.currentTimeMillis() - updated(l[0]) > DAY) due = true;
        if (!due) return;
        busy = true;
        new Thread(() -> {
            boolean any;
            try {
                any = download(false);
            } finally {
                busy = false;
            }
            if (any) main.post(this::changed);
        }, "filters").start();
    }

    /** Ruční aktualizace z nastavení. */
    void updateNow(Runnable done) {
        if (busy) return;
        busy = true;
        new Thread(() -> {
            boolean any;
            try {
                any = download(true);
            } finally {
                busy = false;
            }
            main.post(() -> {
                if (any) changed();
                if (done != null) done.run();
            });
        }, "filters").start();
    }

    private void changed() {
        prefs().edit().putInt("version", version() + 1).apply();
        sendLists();
    }

    /** true = něco nového se stáhlo. */
    private boolean download(boolean force) {
        boolean any = false;
        for (String[] l : LISTS) {
            String id = l[0];
            if (!force && file(id).exists() && System.currentTimeMillis() - updated(id) < DAY) continue;
            status = "Stahuji " + l[1] + "…";
            int r = fetch(id, l[2]);
            if (r < 0 && !l[3].equals(l[2])) r = fetch(id, l[3]);
            if (r >= 0) prefs().edit().putLong("checked:" + id, System.currentTimeMillis()).apply();
            if (r > 0) any = true;
        }
        status = "";
        return any;
    }

    /** 1 = staženo nové, 0 = beze změny (304), -1 = chyba. */
    private int fetch(String id, String url) {
        HttpURLConnection c = null;
        File tmp = new File(file(id).getPath() + ".part");
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setInstanceFollowRedirects(true);
            String etag = prefs().getString("etag:" + id + ":" + url, null);
            if (etag != null && file(id).exists()) c.setRequestProperty("If-None-Match", etag);
            int code = c.getResponseCode();
            if (code == 304) return 0;
            if (code != 200) return -1;
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32768];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                }
                if (total < 1000) return -1;
            }
            if (!tmp.renameTo(file(id))) return -1;
            String e = c.getHeaderField("ETag");
            if (e != null) prefs().edit().putString("etag:" + id + ":" + url, e).apply();
            return 1;
        } catch (Exception e) {
            return -1;
        } finally {
            tmp.delete();
            if (c != null) c.disconnect();
        }
    }

    /** Vlastní seznam (hosts) se změnil. */
    void hostsChanged() {
        sendHosts();
    }

    int userHosts() {
        File f = userFile();
        if (!f.exists()) return 0;
        int n = 0;
        try (InputStream in = new FileInputStream(f)) {
            for (String line : read(in).split("\n")) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#")) n++;
            }
        } catch (Exception ignored) {
        }
        return n;
    }

    // ------------------------------------------------------------------ nastavení po webech

    static String site(String host) {
        if (host == null) return null;
        return host.toLowerCase(java.util.Locale.ROOT);
    }

    static boolean noBlock(Context c, String host) {
        return host != null && sites(c).getBoolean("off:" + site(host), false);
    }

    void setNoBlock(String host, boolean off) {
        if (host == null) return;
        if (off) sites(ctx).edit().putBoolean("off:" + site(host), true).apply();
        else sites(ctx).edit().remove("off:" + site(host)).apply();
        sendConfig();
    }

    /** Domény, které se na webu nikdy neblokují (povolené z diagnostiky). */
    static List<String> allowed(Context c, String host) {
        List<String> out = new ArrayList<>();
        if (host == null) return out;
        for (String d : sites(c).getString("allow:" + site(host), "").split("\n")) if (!d.trim().isEmpty()) out.add(d.trim());
        return out;
    }

    void setAllowed(String host, String domain, boolean on) {
        if (host == null || domain == null) return;
        List<String> l = allowed(ctx, host);
        l.remove(domain);
        if (on) l.add(domain);
        if (l.isEmpty()) sites(ctx).edit().remove("allow:" + site(host)).apply();
        else sites(ctx).edit().putString("allow:" + site(host), String.join("\n", l)).apply();
        sendConfig();
    }

    /** Všechny weby s vlastním nastavením blokování (pro přehled v nastavení). */
    static List<String> customSites(Context c) {
        List<String> out = new ArrayList<>();
        for (String k : sites(c).getAll().keySet()) {
            String h = k.startsWith("off:") ? k.substring(4) : k.startsWith("allow:") ? k.substring(6) : null;
            if (h != null && !out.contains(h)) out.add(h);
        }
        Collections.sort(out);
        return out;
    }
}
