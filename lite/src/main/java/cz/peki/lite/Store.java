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

    static final class Bookmark {
        String title, url, folder;

        Bookmark(String title, String url, String folder) {
            this.title = title;
            this.url = url;
            this.folder = folder == null ? "" : folder;
        }
    }

    private static Store instance;
    final List<Bookmark> bookmarks = new ArrayList<>();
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
        try {
            File f = new File(ctx.getFilesDir(), "bookmarks.json");
            if (f.exists()) {
                JSONArray a = new JSONArray(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    bookmarks.add(new Bookmark(o.optString("title"), o.optString("url"), o.optString("folder")));
                }
            }
        } catch (Exception ignored) {
        }
        // jednorázově: importovaná složka „Rychlý přístup“ → Rychlý přístup na úvodní stránce
        File done = new File(ctx.getFilesDir(), "quick_merged");
        if (!done.exists()) {
            mergeQuick(bookmarks);
            try {
                done.createNewFile();
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean quickFolder(String folder) {
        String last = folder.contains("/") ? folder.substring(folder.lastIndexOf('/') + 1).trim() : folder.trim();
        return last.matches("(?i)rychlý přístup|rychla volba|rychlá volba|zrychlená volba|speed ?dial|quick ?access|top sites");
    }

    /** Záložky ze složky „Rychlý přístup“ (z jiného prohlížeče) přidá do Rychlého přístupu. */
    private void mergeQuick(List<Bookmark> from) {
        boolean changed = false;
        for (Bookmark b : from) {
            if (!quickFolder(b.folder) || isFav(b.url)) continue;
            favs.add(new Item(b.title, b.url, System.currentTimeMillis()));
            changed = true;
        }
        if (changed) write("favs.json", favs);
    }

    private void writeBookmarks() {
        try {
            JSONArray a = new JSONArray();
            for (Bookmark b : bookmarks) a.put(new JSONObject().put("title", b.title).put("url", b.url).put("folder", b.folder));
            File tmp = new File(ctx.getFilesDir(), "bookmarks.json.tmp");
            Files.write(tmp.toPath(), a.toString().getBytes(StandardCharsets.UTF_8));
            tmp.renameTo(new File(ctx.getFilesDir(), "bookmarks.json"));
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ záložky

    boolean isBookmark(String url) {
        for (Bookmark b : bookmarks) if (b.url.equals(url)) return true;
        return false;
    }

    /** true = přidáno, false = odebráno. */
    boolean toggleBookmark(String title, String url) {
        for (int i = 0; i < bookmarks.size(); i++) {
            if (bookmarks.get(i).url.equals(url)) {
                bookmarks.remove(i);
                writeBookmarks();
                return false;
            }
        }
        bookmarks.add(new Bookmark(title == null || title.isEmpty() ? url : title, url, ""));
        writeBookmarks();
        return true;
    }

    void removeBookmark(Bookmark b) {
        bookmarks.remove(b);
        writeBookmarks();
    }

    /** Bez složky nahoře, pak podle složek (pořadí v rámci složky zůstává). */
    List<Bookmark> sortedBookmarks() {
        List<Bookmark> out = new ArrayList<>(bookmarks);
        java.util.Collections.sort(out, (a, b) -> {
            if (a.folder.isEmpty() != b.folder.isEmpty()) return a.folder.isEmpty() ? -1 : 1;
            return a.folder.compareToIgnoreCase(b.folder);
        });
        return out;
    }

    /**
     * Import záložek ze souboru HTML (formát Netscape – export z Firefoxu, Chromu, Edge, PNetu…).
     * Složky se slučují do jedné úrovně („Nadřazená / Podsložka“). Vrátí počet nových.
     */
    int importHtml(String html) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "<H3[^>]*>(.*?)</H3>|<A\\s[^>]*HREF=\"([^\"]+)\"[^>]*>(.*?)</A>|</DL>",
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL).matcher(html);
        java.util.ArrayDeque<String> path = new java.util.ArrayDeque<>();
        String pending = null;
        int added = 0;
        int start = bookmarks.size();
        java.util.Set<String> have = new java.util.HashSet<>();
        for (Bookmark b : bookmarks) have.add(b.url);
        // H3 otevře složku, která trvá do její </DL>
        java.util.ArrayDeque<Integer> folderAt = new java.util.ArrayDeque<>();
        int dl = 0;
        java.util.regex.Matcher dlOpen = java.util.regex.Pattern.compile("<DL>", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(html);
        int pos = 0;
        while (m.find()) {
            // počítat otevřené <DL> mezi nálezy
            dlOpen.region(pos, m.start());
            while (dlOpen.find()) dl++;
            pos = m.end();
            if (m.group(1) != null) {
                path.addLast(unescape(m.group(1)).trim());
                folderAt.push(dl + 1);
            } else if (m.group(2) != null) {
                String url = m.group(2);
                if (!(url.startsWith("http://") || url.startsWith("https://")) || have.contains(url)) continue;
                String title = unescape(m.group(3)).replaceAll("<[^>]+>", "").trim();
                java.util.List<String> parts = new java.util.ArrayList<>(path);
                // kořenové složky prohlížečů vynechat
                while (!parts.isEmpty() && parts.get(0).matches("(?i)bookmarks.*|lišta záložek|panel záložek|nabídka záložek|other bookmarks|ostatní záložky|bookmarks bar|bookmarks toolbar|bookmarks menu|mobile bookmarks")) parts.remove(0);
                bookmarks.add(new Bookmark(title.isEmpty() ? url : title, url, String.join(" / ", parts)));
                have.add(url);
                added++;
            } else {
                // </DL>
                if (!folderAt.isEmpty() && folderAt.peek() == dl) {
                    folderAt.pop();
                    if (!path.isEmpty()) path.removeLast();
                }
                dl--;
            }
        }
        if (added > 0) {
            writeBookmarks();
            mergeQuick(new ArrayList<>(bookmarks.subList(start, bookmarks.size())));
        }
        return added;
    }

    private static String unescape(String s) {
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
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
