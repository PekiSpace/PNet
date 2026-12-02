package cz.peki.lite;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Rychlý přístup (oblíbené), historie a ikony webů – vše jen v telefonu. */
final class Store {
    static final class Item {
        String title, url;
        long time;

        Item(String title, String url, long time) {
            this.title = title;
            this.url = url;
            this.time = time;
        }
    }

    private static Store instance;
    private final Context ctx;
    final List<Item> favs = new ArrayList<>();
    final List<Item> history = new ArrayList<>();
    private final android.util.LruCache<String, Bitmap> icons = new android.util.LruCache<>(96);

    static synchronized Store get(Context c) {
        if (instance == null) instance = new Store(c.getApplicationContext());
        return instance;
    }

    private Store(Context c) {
        ctx = c;
        read("favs.json", favs);
        read("history.json", history);
    }

    private void read(String name, List<Item> into) {
        try {
            File f = new File(ctx.getFilesDir(), name);
            if (!f.exists()) return;
            JSONArray a = new JSONArray(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                into.add(new Item(o.optString("title"), o.optString("url"), o.optLong("time")));
            }
        } catch (Exception ignored) {
        }
    }

    private void write(String name, List<Item> list) {
        try {
            JSONArray a = new JSONArray();
            for (Item it : list) a.put(new JSONObject().put("title", it.title).put("url", it.url).put("time", it.time));
            File tmp = new File(ctx.getFilesDir(), name + ".tmp");
            Files.write(tmp.toPath(), a.toString().getBytes(StandardCharsets.UTF_8));
            tmp.renameTo(new File(ctx.getFilesDir(), name));
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ rychlý přístup

    boolean isFav(String url) {
        for (Item it : favs) if (it.url.equals(url)) return true;
        return false;
    }

    void toggleFav(String title, String url) {
        for (int i = 0; i < favs.size(); i++) {
            if (favs.get(i).url.equals(url)) {
                favs.remove(i);
                write("favs.json", favs);
                return;
            }
        }
        favs.add(new Item(title == null || title.isEmpty() ? url : title, url, System.currentTimeMillis()));
        write("favs.json", favs);
    }

    void removeFav(Item it) {
        favs.remove(it);
        write("favs.json", favs);
    }

    void moveFav(int from, int to) {
        if (from < 0 || from >= favs.size() || to < 0 || to >= favs.size()) return;
        favs.add(to, favs.remove(from));
        write("favs.json", favs);
    }

    void renameFav(Item it, String title) {
        it.title = title;
        write("favs.json", favs);
    }

    // ------------------------------------------------------------------ historie

    void visit(String title, String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return;
        for (int i = 0; i < history.size(); i++) {
            if (history.get(i).url.equals(url)) {
                history.remove(i);
                break;
            }
        }
        history.add(0, new Item(title == null || title.isEmpty() ? url : title, url, System.currentTimeMillis()));
        while (history.size() > 1000) history.remove(history.size() - 1);
        write("history.json", history);
    }

    void retitle(String url, String title) {
        if (title == null || title.isEmpty()) return;
        for (Item it : history) {
            if (it.url.equals(url)) {
                if (!title.equals(it.title)) {
                    it.title = title;
                    write("history.json", history);
                }
                return;
            }
        }
    }

    void removeHistory(Item it) {
        history.remove(it);
        write("history.json", history);
    }

    void clearHistory() {
        history.clear();
        write("history.json", history);
    }

    List<Item> suggest(String q, int max) {
        List<Item> out = new ArrayList<>();
        String l = q.toLowerCase();
        for (Item it : favs) if (out.size() < max && (it.url.toLowerCase().contains(l) || it.title.toLowerCase().contains(l))) out.add(it);
        for (Item it : history) {
            if (out.size() >= max) break;
            if (it.url.toLowerCase().contains(l) || it.title.toLowerCase().contains(l)) {
                boolean dup = false;
                for (Item o : out) if (o.url.equals(it.url)) dup = true;
                if (!dup) out.add(it);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ ikony

    private File iconFile(String host) {
        File dir = new File(ctx.getFilesDir(), "icons");
        dir.mkdirs();
        return new File(dir, host.replaceAll("[^a-zA-Z0-9.-]", "_") + ".png");
    }

    /** Ikonu pošle WebView při návštěvě webu – uloží se jednou, pak se bere z paměti / disku. */
    void saveIcon(String host, Bitmap icon) {
        if (host == null || icon == null) return;
        File f = iconFile(host);
        if (f.exists() && f.length() > 0 && icon.getWidth() < 32) return;
        Bitmap b = icon.getWidth() > 96 ? Bitmap.createScaledBitmap(icon, 96, 96 * icon.getHeight() / icon.getWidth(), true) : icon;
        try (FileOutputStream out = new FileOutputStream(f)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
            icons.put(host, b);
        } catch (Exception ignored) {
        }
    }

    Bitmap icon(String host) {
        if (host == null) return null;
        Bitmap b = icons.get(host);
        if (b != null) return b;
        File f = iconFile(host);
        b = f.exists() ? BitmapFactory.decodeFile(f.getPath()) : null;
        if (b != null) icons.put(host, b);
        return b;
    }
}
