package cz.peki.web;

import android.app.DownloadManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.mozilla.geckoview.WebResponse;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Stahování souborů, které Gecko předá aplikaci (odpověď i s cookies přihlášení):
 * zapíše je do složky Stažené (Android 10+ přes MediaStore, starší do složky aplikace a do správce stahování).
 */
final class Downloader {
    static final int RUNNING = 0, DONE = 1, FAILED = 2;

    /** Jedno stažení zapsané aplikací. */
    static final class Item {
        String id, name, uri, mime;
        long size, time;
        int state;
    }

    /** Průběh běžících stažení: id → {staženo, celkem}. */
    static final Map<String, long[]> progress = new ConcurrentHashMap<>();

    private static final ExecutorService io = Executors.newFixedThreadPool(2);
    private static final Handler main = new Handler(Looper.getMainLooper());

    private Downloader() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("files", Context.MODE_PRIVATE);
    }

    static synchronized List<Item> items(Context c) {
        List<Item> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Item it = new Item();
                it.id = o.getString("id");
                it.name = o.optString("name");
                it.uri = o.optString("uri", null);
                it.mime = o.optString("mime", null);
                it.size = o.optLong("size");
                it.time = o.optLong("time");
                it.state = o.optInt("state");
                // rozdělané z minulého spuštění už nedoběhne
                if (it.state == RUNNING && !progress.containsKey(it.id)) it.state = FAILED;
                out.add(it);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static synchronized void save(Context c, List<Item> list) {
        JSONArray a = new JSONArray();
        try {
            for (Item it : list) {
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("name", it.name);
                if (it.uri != null) o.put("uri", it.uri);
                if (it.mime != null) o.put("mime", it.mime);
                o.put("size", it.size);
                o.put("time", it.time);
                o.put("state", it.state);
                a.put(o);
            }
        } catch (Exception ignored) {
        }
        prefs(c).edit().putString("list", a.toString()).apply();
    }

    private static synchronized void put(Context c, Item item) {
        List<Item> list = items(c);
        list.removeIf(x -> x.id.equals(item.id));
        list.add(item);
        save(c, list);
    }

    static synchronized void remove(Context c, String id) {
        List<Item> list = items(c);
        list.removeIf(x -> x.id.equals(id));
        save(c, list);
    }

    /** Uloží odpověď, kterou Gecko neumí zobrazit (soubor ke stažení). */
    static void save(Context c, WebResponse response) {
        Context app = c.getApplicationContext();
        Map<String, String> h = response.headers;
        String disposition = header(h, "Content-Disposition");
        String mime = header(h, "Content-Type");
        if (mime != null) {
            int semi = mime.indexOf(';');
            if (semi > 0) mime = mime.substring(0, semi).trim();
        }
        String name = URLUtil.guessFileName(response.uri, disposition, mime);
        if ((mime == null || mime.isEmpty() || "application/octet-stream".equals(mime)) && name.contains(".")) {
            String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase();
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (m != null) mime = m;
        }
        if (mime == null || mime.isEmpty()) mime = "application/octet-stream";
        long total = -1;
        try {
            String len = header(h, "Content-Length");
            if (len != null) total = Long.parseLong(len.trim());
        } catch (Exception ignored) {
        }

        Item it = new Item();
        it.id = UUID.randomUUID().toString();
        it.name = name;
        it.mime = mime;
        it.time = System.currentTimeMillis();
        it.state = RUNNING;
        progress.put(it.id, new long[]{0, total});
        put(app, it);
        Toast.makeText(c, "Stahuji " + name, Toast.LENGTH_SHORT).show();

        InputStream body = response.body;
        String finalMime = mime;
        long finalTotal = total;
        io.execute(() -> {
            boolean ok = false;
            try {
                if (body == null) throw new Exception("prázdná odpověď");
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentResolver cr = app.getContentResolver();
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    v.put(MediaStore.Downloads.MIME_TYPE, finalMime);
                    v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    v.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) throw new Exception("nejde vytvořit soubor");
                    try (OutputStream out = cr.openOutputStream(uri)) {
                        it.size = copy(body, out, it.id);
                    } catch (Exception e) {
                        cr.delete(uri, null, null);
                        throw e;
                    }
                    v.clear();
                    v.put(MediaStore.Downloads.IS_PENDING, 0);
                    cr.update(uri, v, null, null);
                    it.uri = uri.toString();
                    it.state = DONE;
                    put(app, it);
                } else {
                    // Android 8–9: do složky aplikace a zapsat do systémového správce stahování
                    File dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (dir == null) throw new Exception("úložiště není dostupné");
                    dir.mkdirs();
                    File f = unique(dir, name);
                    try (OutputStream out = new FileOutputStream(f)) {
                        it.size = copy(body, out, it.id);
                    }
                    @SuppressWarnings("deprecation")
                    long id = ((DownloadManager) app.getSystemService(Context.DOWNLOAD_SERVICE))
                            .addCompletedDownload(f.getName(), f.getName(), true, finalMime, f.getPath(), f.length(), true);
                    DownloadsActivity.remember(app, id);
                    remove(app, it.id);
                }
                ok = true;
            } catch (Exception e) {
                it.state = FAILED;
                put(app, it);
            } finally {
                progress.remove(it.id);
                try {
                    if (body != null) body.close();
                } catch (Exception ignored) {
                }
            }
            boolean done = ok;
            main.post(() -> Toast.makeText(app, done ? "Staženo: " + name : "Stažení se nepovedlo: " + name,
                    Toast.LENGTH_SHORT).show());
            if (ok && it.uri != null) notifyDone(app, it);
            if (finalTotal < 0) progress.remove(it.id);
        });
    }

    private static final String CHANNEL = "downloads";

    /** Oznámení „Staženo“ – klepnutím se soubor otevře. */
    private static void notifyDone(Context c, Item it) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(new android.app.NotificationChannel(CHANNEL, "Stažené soubory",
                    android.app.NotificationManager.IMPORTANCE_LOW));
        }
        android.content.Intent open = new android.content.Intent(android.content.Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse(it.uri), it.mime)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION | android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        android.app.PendingIntent pi = android.app.PendingIntent.getActivity(c, it.id.hashCode(), open,
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        android.app.Notification n = new android.app.Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle("Staženo")
                .setContentText(it.name)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        try {
            nm.notify(it.id.hashCode(), n);
        } catch (Exception ignored) {
        }
    }

    private static long copy(InputStream in, OutputStream out, String id) throws Exception {
        byte[] buf = new byte[64 * 1024];
        long n = 0;
        int r;
        long[] p = progress.get(id);
        while ((r = in.read(buf)) > 0) {
            out.write(buf, 0, r);
            n += r;
            if (p != null) p[0] = n;
        }
        return n;
    }

    private static File unique(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String base = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        for (int i = 1; ; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
    }

    private static String header(Map<String, String> h, String key) {
        if (h == null) return null;
        for (Map.Entry<String, String> e : h.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) return e.getValue();
        }
        return null;
    }

    /** Přímý odkaz (video z X apod.) přes systémového správce stahování. */
    static void url(Context c, String url, String userAgent, String mime, String fileName) {
        if (url == null || url.startsWith("blob:") || url.startsWith("data:")) {
            Toast.makeText(c, "Tenhle typ stahování zatím neumím", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            String name = fileName != null ? fileName : URLUtil.guessFileName(url, null, mime);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            if (mime != null) r.setMimeType(mime);
            if (userAgent != null) r.addRequestHeader("User-Agent", userAgent);
            r.setTitle(name);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            if (Build.VERSION.SDK_INT >= 29) {
                r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            } else {
                r.setDestinationInExternalFilesDir(c, Environment.DIRECTORY_DOWNLOADS, name);
            }
            long id = ((DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE)).enqueue(r);
            DownloadsActivity.remember(c, id);
            Toast.makeText(c, "Stahuji " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(c, "Stažení se nepovedlo", Toast.LENGTH_SHORT).show();
        }
    }
}
