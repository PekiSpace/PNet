package cz.peki.web;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/** Historie prohlížení – jen v telefonu (SQLite), nikam se neodesílá. */
public class HistoryDb extends SQLiteOpenHelper {

    public static class Entry {
        public final String url;
        public final String title;
        public final long last;

        Entry(String url, String title, long last) {
            this.url = url;
            this.title = title;
            this.last = last;
        }
    }

    private static HistoryDb instance;

    public static synchronized HistoryDb get(Context c) {
        if (instance == null) instance = new HistoryDb(c.getApplicationContext());
        return instance;
    }

    private HistoryDb(Context c) {
        super(c, "history.db", null, 1);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE history (url TEXT PRIMARY KEY, title TEXT, visits INTEGER NOT NULL DEFAULT 1, last INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX history_last ON history(last)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
    }

    /** Zapíše návštěvu: nová adresa se přidá, u známé se zvýší počet návštěv. */
    public void visit(String url, String title) {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        db.execSQL("UPDATE history SET visits = visits + 1, last = ?" + (title != null && !title.isEmpty() ? ", title = ?" : "") + " WHERE url = ?",
                title != null && !title.isEmpty() ? new Object[]{now, title, url} : new Object[]{now, url});
        if (changes(db) == 0) {
            ContentValues v = new ContentValues();
            v.put("url", url);
            v.put("title", title);
            v.put("visits", 1);
            v.put("last", now);
            db.insertWithOnConflict("history", null, v, SQLiteDatabase.CONFLICT_IGNORE);
        }
    }

    public void setTitle(String url, String title) {
        if (url == null || title == null || title.isEmpty()) return;
        ContentValues v = new ContentValues();
        v.put("title", title);
        getWritableDatabase().update("history", v, "url = ?", new String[]{url});
    }

    /** Návrhy do adresního řádku: shoda v adrese nebo názvu, nejnavštěvovanější první. */
    public List<Entry> suggest(String q, int limit) {
        String like = "%" + escape(q) + "%";
        return query("url LIKE ? ESCAPE '\\' OR title LIKE ? ESCAPE '\\'", new String[]{like, like},
                "visits DESC, last DESC", limit);
    }

    /** Seznam pro obrazovku Historie: nejnovější první, volitelně filtrovaný. */
    public List<Entry> recent(String filter, int limit) {
        if (filter == null || filter.trim().isEmpty()) return query(null, null, "last DESC", limit);
        String like = "%" + escape(filter.trim()) + "%";
        return query("url LIKE ? ESCAPE '\\' OR title LIKE ? ESCAPE '\\'", new String[]{like, like}, "last DESC", limit);
    }

    /** Nejnavštěvovanější weby – za každý host jedna (nejčastější) adresa. */
    public List<Entry> topSites(int limit) {
        List<Entry> out = new ArrayList<>();
        java.util.Set<String> hosts = new java.util.HashSet<>();
        for (Entry e : query("visits > 1", null, "visits DESC, last DESC", 300)) {
            String h = android.net.Uri.parse(e.url).getHost();
            if (h == null || !hosts.add(h.startsWith("www.") ? h.substring(4) : h)) continue;
            out.add(e);
            if (out.size() >= limit) break;
        }
        return out;
    }

    public void delete(String url) {
        getWritableDatabase().delete("history", "url = ?", new String[]{url});
    }

    public void clear() {
        getWritableDatabase().delete("history", null, null);
    }

    private List<Entry> query(String where, String[] args, String order, int limit) {
        List<Entry> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("history", new String[]{"url", "title", "last"},
                where, args, null, null, order, String.valueOf(limit))) {
            while (c.moveToNext()) out.add(new Entry(c.getString(0), c.getString(1), c.getLong(2)));
        }
        return out;
    }

    private static int changes(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery("SELECT changes()", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
