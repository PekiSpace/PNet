package cz.peki.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Stahování z PBrowseru (přes systémového správce stahování). */
public class DownloadsActivity extends Activity {

    // ------------------------------------------------------------------ seznam ID stažených souborů

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("downloads", MODE_PRIVATE);
    }

    static void remember(Context c, long id) {
        Set<String> s = new HashSet<>(prefs(c).getStringSet("ids", new HashSet<>()));
        s.add(String.valueOf(id));
        prefs(c).edit().putStringSet("ids", s).apply();
    }

    static void forget(Context c, long id) {
        Set<String> s = new HashSet<>(prefs(c).getStringSet("ids", new HashSet<>()));
        s.remove(String.valueOf(id));
        prefs(c).edit().putStringSet("ids", s).apply();
    }

    static long[] ids(Context c) {
        Set<String> s = prefs(c).getStringSet("ids", new HashSet<>());
        long[] out = new long[s.size()];
        int i = 0;
        for (String x : s) out[i++] = Long.parseLong(x);
        return out;
    }

    // ------------------------------------------------------------------ uložené stránky (MHTML)

    static final String EXTRA_PAGE = "page";

    static void rememberPage(Context c, String path, String title) {
        c.getSharedPreferences("pages", MODE_PRIVATE).edit().putString(path, title).apply();
    }

    // ------------------------------------------------------------------ obrazovka

    private static final class Item {
        long id;
        String title;
        int status;
        long done, total, time;
    }

    private LinearLayout list;
    private DownloadManager dm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::render;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(8), dp(4), dp(8));
        TextView title = Ui.text(this, "Stahování", 26, Ui.TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView folder = Ui.text(this, "Složka", 14, Ui.ACCENT_LIGHT);
        folder.setPadding(dp(12), dp(10), dp(12), dp(10));
        folder.setOnClickListener(v -> {
            try {
                startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
            } catch (ActivityNotFoundException e) {
                Toast.makeText(this, "Správce stahování nejde otevřít", Toast.LENGTH_SHORT).show();
            }
        });
        head.addView(folder);
        head.addView(Ui.iconButton(this, "✕", v -> finish()));
        root.addView(head);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), 0, dp(12), dp(24));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        Ui.edgeToEdge(this, root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresh);
    }

    private List<Item> query() {
        List<Item> out = new ArrayList<>();
        long[] ids = ids(this);
        if (ids.length == 0) return out;
        Set<Long> seen = new HashSet<>();
        try (Cursor c = dm.query(new DownloadManager.Query().setFilterById(ids))) {
            if (c == null) return out;
            while (c.moveToNext()) {
                Item it = new Item();
                it.id = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID));
                it.title = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE));
                it.status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                it.done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                it.total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                it.time = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP));
                out.add(it);
                seen.add(it.id);
            }
        }
        // stažení smazaná jinde zmizí i ze seznamu
        for (long id : ids) if (!seen.contains(id)) forget(this, id);
        out.sort((a, b) -> Long.compare(b.time, a.time));
        return out;
    }

    private void renderPages() {
        SharedPreferences sp = getSharedPreferences("pages", MODE_PRIVATE);
        List<java.util.Map.Entry<String, ?>> pages = new ArrayList<>(sp.getAll().entrySet());
        pages.removeIf(e -> !new java.io.File(e.getKey()).exists());
        if (pages.isEmpty()) return;
        pages.sort((a, b) -> Long.compare(new java.io.File(b.getKey()).lastModified(), new java.io.File(a.getKey()).lastModified()));
        TextView h = Ui.text(this, "Uložené stránky", 14, Ui.ACCENT_LIGHT);
        h.setPadding(dp(6), dp(10), 0, dp(2));
        list.addView(h);
        for (java.util.Map.Entry<String, ?> e : pages) {
            java.io.File f = new java.io.File(e.getKey());
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(12), dp(8), dp(12));
            row.setBackground(Ui.round(Ui.CARD, dp(16)));
            ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.ic_article);
            icon.setColorFilter(Ui.ACCENT_LIGHT);
            row.addView(icon, new LinearLayout.LayoutParams(dp(26), dp(26)));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(14), 0, dp(4), 0);
            texts.addView(Ui.line(this, String.valueOf(e.getValue()), 15, Ui.TEXT));
            texts.addView(Ui.line(this, Formatter.formatShortFileSize(this, f.length()) + " · "
                    + DateUtils.getRelativeTimeSpanString(f.lastModified()), 12, Ui.TEXT_DIM));
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            row.setOnClickListener(v -> {
                setResult(RESULT_OK, new Intent().putExtra(EXTRA_PAGE, f.getPath()));
                finish();
            });
            row.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setTitle(String.valueOf(e.getValue()))
                        .setItems(new String[]{"Smazat"}, (d, w) -> {
                            f.delete();
                            sp.edit().remove(e.getKey()).apply();
                            render();
                        }).show();
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            list.addView(row, lp);
        }
        TextView h2 = Ui.text(this, "Stažené soubory", 14, Ui.ACCENT_LIGHT);
        h2.setPadding(dp(6), dp(18), 0, dp(2));
        list.addView(h2);
    }

    private void render() {
        handler.removeCallbacks(refresh);
        list.removeAllViews();
        renderPages();
        List<Item> items = query();
        if (items.isEmpty()) {
            TextView empty = Ui.text(this, "Zatím nic staženo.", 14, Ui.TEXT_DIM);
            empty.setPadding(dp(8), dp(16), 0, 0);
            list.addView(empty);
            return;
        }
        boolean running = false;
        for (Item it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(12), dp(8), dp(12));
            row.setBackground(Ui.round(Ui.CARD, dp(16)));
            ImageView icon = new ImageView(this);
            icon.setImageResource(it.title != null && it.title.toLowerCase().endsWith(".mp4") ? R.drawable.ic_movie : R.drawable.ic_download);
            icon.setColorFilter(Ui.ACCENT_LIGHT);
            row.addView(icon, new LinearLayout.LayoutParams(dp(26), dp(26)));

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(14), 0, dp(4), 0);
            texts.addView(Ui.line(this, it.title, 15, Ui.TEXT));
            String sub;
            switch (it.status) {
                case DownloadManager.STATUS_SUCCESSFUL:
                    sub = Formatter.formatShortFileSize(this, it.total) + " · " + DateUtils.getRelativeTimeSpanString(it.time);
                    break;
                case DownloadManager.STATUS_FAILED:
                    sub = "Nepovedlo se";
                    break;
                case DownloadManager.STATUS_PAUSED:
                    sub = "Pozastaveno (čeká na síť)";
                    running = true;
                    break;
                default:
                    sub = it.total > 0
                            ? Formatter.formatShortFileSize(this, it.done) + " z " + Formatter.formatShortFileSize(this, it.total)
                            : "Stahuji… " + Formatter.formatShortFileSize(this, it.done);
                    running = true;
            }
            texts.addView(Ui.line(this, sub, 12, it.status == DownloadManager.STATUS_FAILED ? Ui.WARN : Ui.TEXT_DIM));
            if (it.status == DownloadManager.STATUS_RUNNING || it.status == DownloadManager.STATUS_PENDING) {
                ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                pb.setIndeterminate(it.total <= 0);
                pb.setMax(1000);
                if (it.total > 0) pb.setProgress((int) (it.done * 1000 / it.total));
                pb.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
                texts.addView(pb, new LinearLayout.LayoutParams(-1, dp(6)));
            }
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            row.setOnClickListener(v -> open(it));
            row.setOnLongClickListener(v -> {
                ask(it);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            list.addView(row, lp);
        }
        if (running) handler.postDelayed(refresh, 1000);
    }

    private void open(Item it) {
        if (it.status != DownloadManager.STATUS_SUCCESSFUL) {
            ask(it);
            return;
        }
        Uri uri = dm.getUriForDownloadedFile(it.id);
        if (uri == null) {
            Toast.makeText(this, "Soubor už neexistuje", Toast.LENGTH_SHORT).show();
            return;
        }
        String mime = dm.getMimeTypeForDownloadedFile(it.id);
        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Žádná aplikace tenhle soubor neotevře", Toast.LENGTH_SHORT).show();
        }
    }

    private void ask(Item it) {
        boolean done = it.status == DownloadManager.STATUS_SUCCESSFUL || it.status == DownloadManager.STATUS_FAILED;
        new AlertDialog.Builder(this)
                .setTitle(it.title)
                .setItems(done ? new String[]{"Odebrat ze seznamu", "Smazat soubor"} : new String[]{"Zrušit stahování"}, (d, w) -> {
                    if (done && w == 0) {
                        forget(this, it.id);
                    } else {
                        dm.remove(it.id);
                        forget(this, it.id);
                    }
                    render();
                })
                .show();
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
