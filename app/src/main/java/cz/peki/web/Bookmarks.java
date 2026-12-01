package cz.peki.web;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Oblíbené (záložky se složkami) a ikony webů – jen v telefonu. Import/export ve formátu HTML prohlížečů. */
final class Bookmarks extends SQLiteOpenHelper {
    static final long ROOT = 0;

    static final class Item {
        long id;
        long parent;
        String title;
        String url;          // null = složka

        boolean isFolder() {
            return url == null;
        }
    }

    private static Bookmarks instance;
    private final Context ctx;

    static synchronized Bookmarks get(Context c) {
        if (instance == null) instance = new Bookmarks(c.getApplicationContext());
        return instance;
    }

    private Bookmarks(Context c) {
        super(c, "bookmarks.db", null, 1);
        ctx = c;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE bookmarks (id INTEGER PRIMARY KEY AUTOINCREMENT, parent INTEGER NOT NULL DEFAULT 0, "
                + "title TEXT, url TEXT, position INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX bookmarks_parent ON bookmarks(parent, position)");
        db.execSQL("CREATE INDEX bookmarks_url ON bookmarks(url)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int o, int n) {
    }

    // ------------------------------------------------------------------ čtení

    static final String QUICK = "Rychlý přístup";

    /** Složka „Rychlý přístup“ – její záložky jsou na úvodní stránce. Když chybí, založí se. */
    long quickAccess() {
        android.content.SharedPreferences sp = ctx.getSharedPreferences("bookmarks", Context.MODE_PRIVATE);
        long id = sp.getLong("quick", -1);
        Item f = id > 0 ? byId(id) : null;
        if (f == null || !f.isFolder()) {
            id = addFolder(ROOT, QUICK);
            // na začátek seznamu
            ContentValues v = new ContentValues();
            v.put("position", -1);
            getWritableDatabase().update("bookmarks", v, "id = ?", new String[]{String.valueOf(id)});
            sp.edit().putLong("quick", id).apply();
        }
        return id;
    }

    boolean isQuickAccess(long id) {
        return id > 0 && ctx.getSharedPreferences("bookmarks", Context.MODE_PRIVATE).getLong("quick", -1) == id;
    }

    List<Item> list(long parent) {
        List<Item> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("bookmarks", new String[]{"id", "parent", "title", "url"},
                "parent = ?", new String[]{String.valueOf(parent)}, null, null, "url IS NOT NULL, position, id")) {
            while (c.moveToNext()) out.add(item(c));
        }
        return out;
    }

    /** Záložky z Rychlého přístupu – dlaždice na úvodní stránce. */
    List<Item> top(int limit) {
        List<Item> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("bookmarks", new String[]{"id", "parent", "title", "url"},
                "parent = ? AND url IS NOT NULL", new String[]{String.valueOf(quickAccess())}, null, null, "position, id",
                String.valueOf(limit))) {
            while (c.moveToNext()) out.add(item(c));
        }
        return out;
    }

    Item byId(long id) {
        try (Cursor c = getReadableDatabase().query("bookmarks", new String[]{"id", "parent", "title", "url"},
                "id = ?", new String[]{String.valueOf(id)}, null, null, null)) {
            return c.moveToFirst() ? item(c) : null;
        }
    }

    Item byUrl(String url) {
        if (url == null) return null;
        try (Cursor c = getReadableDatabase().query("bookmarks", new String[]{"id", "parent", "title", "url"},
                "url = ?", new String[]{url}, null, null, null, "1")) {
            return c.moveToFirst() ? item(c) : null;
        }
    }

    int count() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM bookmarks WHERE url IS NOT NULL", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /** Všechny složky (pro výběr při přesunu), s odsazením podle hloubky. */
    List<Item> folders() {
        List<Item> out = new ArrayList<>();
        Item root = new Item();
        root.id = ROOT;
        root.title = "Oblíbené";
        out.add(root);
        addFolders(out, ROOT, 1);
        return out;
    }

    private void addFolders(List<Item> out, long parent, int depth) {
        for (Item i : list(parent)) {
            if (!i.isFolder()) continue;
            Item copy = new Item();
            copy.id = i.id;
            copy.parent = i.parent;
            copy.title = repeat("    ", depth) + i.title;
            out.add(copy);
            if (depth < 8) addFolders(out, i.id, depth + 1);
        }
    }

    private static Item item(Cursor c) {
        Item i = new Item();
        i.id = c.getLong(0);
        i.parent = c.getLong(1);
        i.title = c.getString(2);
        i.url = c.isNull(3) ? null : c.getString(3);
        return i;
    }

    // ------------------------------------------------------------------ zápis

    long add(long parent, String title, String url) {
        ContentValues v = new ContentValues();
        v.put("parent", parent);
        v.put("title", title == null || title.isEmpty() ? url : title);
        v.put("url", url);
        v.put("position", nextPosition(parent));
        v.put("created", System.currentTimeMillis());
        return getWritableDatabase().insert("bookmarks", null, v);
    }

    long addFolder(long parent, String title) {
        return add(parent, title, null);
    }

    void update(long id, String title, String url, long parent) {
        Item old = byId(id);
        ContentValues v = new ContentValues();
        v.put("title", title);
        if (url != null) v.put("url", url);
        if (old != null && old.parent != parent && parent != id && !isInside(parent, id)) {
            v.put("parent", parent);
            v.put("position", nextPosition(parent));
        }
        getWritableDatabase().update("bookmarks", v, "id = ?", new String[]{String.valueOf(id)});
    }

    /** Posune položku o krok nahoru/dolů v její složce. */
    void move(long id, int delta) {
        Item it = byId(id);
        if (it == null) return;
        List<Item> l = list(it.parent);
        int i = -1;
        for (int k = 0; k < l.size(); k++) if (l.get(k).id == id) i = k;
        int j = i + delta;
        if (i < 0 || j < 0 || j >= l.size()) return;
        Item other = l.get(j);
        l.set(j, it);
        l.set(i, other);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (int k = 0; k < l.size(); k++) {
                ContentValues v = new ContentValues();
                v.put("position", k);
                db.update("bookmarks", v, "id = ?", new String[]{String.valueOf(l.get(k).id)});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** Přesune položku na místo jiné ve stejné složce (přetažení dlaždice). */
    void moveTo(long id, long targetId) {
        Item it = byId(id);
        Item target = byId(targetId);
        if (it == null || target == null || it.parent != target.parent || id == targetId) return;
        List<Item> l = list(it.parent);
        int from = -1, to = -1;
        for (int k = 0; k < l.size(); k++) {
            if (l.get(k).id == id) from = k;
            if (l.get(k).id == targetId) to = k;
        }
        if (from < 0 || to < 0) return;
        l.add(to, l.remove(from));
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (int k = 0; k < l.size(); k++) {
                ContentValues v = new ContentValues();
                v.put("position", k);
                db.update("bookmarks", v, "id = ?", new String[]{String.valueOf(l.get(k).id)});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void delete(long id) {
        for (Item child : list(id)) delete(child.id);
        getWritableDatabase().delete("bookmarks", "id = ?", new String[]{String.valueOf(id)});
    }

    void deleteUrl(String url) {
        Item i;
        while ((i = byUrl(url)) != null) delete(i.id);
    }

    private boolean isInside(long folder, long ancestor) {
        long cur = folder;
        for (int depth = 0; cur != ROOT && depth < 50; depth++) {
            if (cur == ancestor) return true;
            Item i = byId(cur);
            if (i == null) return false;
            cur = i.parent;
        }
        return false;
    }

    private int nextPosition(long parent) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COALESCE(MAX(position), -1) + 1 FROM bookmarks WHERE parent = ?",
                new String[]{String.valueOf(parent)})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    // ------------------------------------------------------------------ import / export (Netscape HTML)

    /**
     * Načte záložky z HTML exportu (Firefox, Waterfox, Chrome, Brave …) do složky {@code into}.
     * Vrací počet přidaných záložek (duplicity ve stejné složce přeskočí).
     */
    int importHtml(String html, long into) {
        Pattern tag = Pattern.compile("<(/?)(dl|h3|a)\\b([^>]*)>", Pattern.CASE_INSENSITIVE);
        Pattern href = Pattern.compile("href\\s*=\\s*\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
        Matcher m = tag.matcher(html);
        Matcher endH3 = Pattern.compile("</h3>", Pattern.CASE_INSENSITIVE).matcher(html);
        Matcher endA = Pattern.compile("</a>", Pattern.CASE_INSENSITIVE).matcher(html);
        List<Long> stack = new ArrayList<>();
        long current = into;
        String pendingFolder = null;
        boolean first = true;
        int added = 0;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            while (m.find()) {
                boolean close = !m.group(1).isEmpty();
                String name = m.group(2).toLowerCase(Locale.ROOT);
                if (name.equals("h3") && !close) {
                    int end = endH3.find(m.end()) ? endH3.start() : -1;
                    pendingFolder = end > 0 ? unescape(html.substring(m.end(), end)).trim() : "Složka";
                } else if (name.equals("dl") && !close) {
                    stack.add(current);
                    if (pendingFolder != null) {
                        current = addFolder(current, pendingFolder.isEmpty() ? "Složka" : pendingFolder);
                        pendingFolder = null;
                    } else if (!first) {
                        current = addFolder(current, "Složka");
                    }
                    first = false;
                } else if (name.equals("dl")) {
                    if (!stack.isEmpty()) current = stack.remove(stack.size() - 1);
                } else if (name.equals("a") && !close) {
                    Matcher h = href.matcher(m.group(3));
                    if (!h.find()) continue;
                    String url = unescape(h.group(1)).trim();
                    if (!(url.startsWith("http://") || url.startsWith("https://"))) continue;   // place:, javascript: …
                    int end = endA.find(m.end()) ? endA.start() : -1;
                    String title = end > 0 ? unescape(html.substring(m.end(), end)).trim() : url;
                    if (existsIn(current, url)) continue;
                    add(current, title, url);
                    added++;
                }
            }
            removeEmptyFolders(into);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return added;
    }

    private boolean existsIn(long parent, String url) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM bookmarks WHERE parent = ? AND url = ? LIMIT 1",
                new String[]{String.valueOf(parent), url})) {
            return c.moveToFirst();
        }
    }

    private boolean removeEmptyFolders(long parent) {
        boolean empty = true;
        for (Item i : list(parent)) {
            if (i.isFolder()) {
                if (removeEmptyFolders(i.id)) delete(i.id);
                else empty = false;
            } else {
                empty = false;
            }
        }
        return empty;
    }

    /** Export všech oblíbených do HTML, které načte každý prohlížeč. */
    String exportHtml() {
        StringBuilder b = new StringBuilder();
        b.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
                .append("<!-- This is an automatically generated file. It will be read and overwritten. DO NOT EDIT! -->\n")
                .append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
                .append("<TITLE>Bookmarks</TITLE>\n<H1>Oblíbené PNet</H1>\n");
        exportFolder(b, ROOT, 0);
        return b.toString();
    }

    private void exportFolder(StringBuilder b, long parent, int depth) {
        String pad = repeat("    ", depth);
        b.append(pad).append("<DL><p>\n");
        for (Item i : list(parent)) {
            if (i.isFolder()) {
                b.append(pad).append("    <DT><H3>").append(escape(i.title)).append("</H3>\n");
                exportFolder(b, i.id, depth + 1);
            } else {
                b.append(pad).append("    <DT><A HREF=\"").append(escape(i.url)).append("\">")
                        .append(escape(i.title)).append("</A>\n");
            }
        }
        b.append(pad).append("</DL><p>\n");
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String unescape(String s) {
        s = s.replaceAll("<[^>]*>", "");
        Matcher m = Pattern.compile("&#(x?)([0-9a-fA-F]+);").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            int cp;
            try {
                cp = Integer.parseInt(m.group(2), m.group(1).isEmpty() ? 10 : 16);
            } catch (NumberFormatException e) {
                cp = '?';
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
        }
        m.appendTail(sb);
        return sb.toString().replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&apos;", "'").replace("&nbsp;", " ").replace("&amp;", "&");
    }

    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }

    // ------------------------------------------------------------------ záloha (JSON strom)

    org.json.JSONArray tree(long parent) throws org.json.JSONException {
        org.json.JSONArray a = new org.json.JSONArray();
        for (Item i : list(parent)) {
            org.json.JSONObject o = new org.json.JSONObject().put("title", i.title);
            if (i.isFolder()) {
                o.put("folder", true).put("children", tree(i.id));
                if (isQuickAccess(i.id)) o.put("quick", true);
            } else {
                o.put("url", i.url);
            }
            a.put(o);
        }
        return a;
    }

    /** Přidá strom ze zálohy; složka Rychlý přístup se sloučí s tou stávající. Duplicity přeskočí. */
    void importTree(org.json.JSONArray a, long parent) {
        for (int k = 0; k < a.length(); k++) {
            org.json.JSONObject o = a.optJSONObject(k);
            if (o == null) continue;
            if (o.optBoolean("folder")) {
                long id;
                if (o.optBoolean("quick")) id = quickAccess();
                else {
                    id = -1;
                    for (Item i : list(parent)) if (i.isFolder() && i.title.equals(o.optString("title"))) id = i.id;
                    if (id < 0) id = addFolder(parent, o.optString("title", "Složka"));
                }
                org.json.JSONArray ch = o.optJSONArray("children");
                if (ch != null) importTree(ch, id);
            } else {
                String url = o.optString("url", null);
                if (url != null && !existsIn(parent, url)) add(parent, o.optString("title", url), url);
            }
        }
    }

    // ------------------------------------------------------------------ ikony webů

    private File iconFile(String host) {
        File dir = new File(ctx.getFilesDir(), "icons");
        dir.mkdirs();
        return new File(dir, host.replaceAll("[^a-zA-Z0-9.-]", "_") + ".png");
    }

    // načtené ikony v paměti – úvodní stránka je při každém zobrazení nečte znovu z disku
    private final android.util.LruCache<String, Bitmap> mem = new android.util.LruCache<>(96);
    // weby, pro které se ikona v tomhle běhu aplikace už stahovala (ať se nezkouší dokola)
    private final java.util.Set<String> tried = new java.util.HashSet<>();

    /** Uloží ikonu webu, kterou poslala stránka. */
    void saveIcon(String host, Bitmap icon) {
        if (host == null || icon == null) return;
        File f = iconFile(host);
        if (f.exists() && f.length() > 0 && icon.getWidth() < 32) return;    // nepřepisovat lepší menší
        Bitmap b = icon.getWidth() > 96 ? Bitmap.createScaledBitmap(icon, 96, 96 * icon.getHeight() / icon.getWidth(), true) : icon;
        try (FileOutputStream out = new FileOutputStream(f)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
            mem.put(host, b);
        } catch (Exception ignored) {
        }
    }

    Bitmap icon(String host) {
        if (host == null) return null;
        Bitmap b = mem.get(host);
        if (b != null) return b;
        File f = iconFile(host);
        b = f.exists() ? BitmapFactory.decodeFile(f.getPath()) : null;
        if (b != null) mem.put(host, b);
        return b;
    }

    /**
     * Web bez uložené ikony (třeba po obnovení ze zálohy): stáhne ji jednou z webu
     * (apple-touch-icon, jinak favicon.ico), uloží a předá. Bez úspěchu se v tomhle běhu už nezkouší.
     */
    void fetchIcon(String host, java.util.function.Consumer<Bitmap> done) {
        if (host == null || icon(host) != null || !tried.add(host)) return;
        fetchIcon(host, new String[]{"/apple-touch-icon.png", "/favicon.ico"}, 0, done);
    }

    private void fetchIcon(String host, String[] paths, int i, java.util.function.Consumer<Bitmap> done) {
        if (i >= paths.length) return;
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        try {
            org.mozilla.geckoview.WebRequest req = new org.mozilla.geckoview.WebRequest.Builder("https://" + host + paths[i]).build();
            new org.mozilla.geckoview.GeckoWebExecutor(Gecko.runtime(ctx)).fetch(req).accept(r -> new Thread(() -> {
                // čtení těla odpovědi blokuje – mimo hlavní vlákno
                Bitmap b = null;
                if (r != null && r.statusCode < 400 && r.body != null) {
                    try (java.io.InputStream in = r.body) {
                        b = BitmapFactory.decodeStream(in);
                    } catch (Exception ignored) {
                    }
                }
                Bitmap got = b != null && b.getWidth() >= 16 ? b : null;
                main.post(() -> {
                    if (got != null) {
                        saveIcon(host, got);
                        Bitmap saved = icon(host);
                        if (saved != null) done.accept(saved);
                    } else {
                        fetchIcon(host, paths, i + 1, done);
                    }
                });
            }).start(), e -> main.post(() -> fetchIcon(host, paths, i + 1, done)));
        } catch (Exception ignored) {
        }
    }
}
