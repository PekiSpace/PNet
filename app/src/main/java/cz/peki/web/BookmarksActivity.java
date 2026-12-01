package cz.peki.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Oblíbené: složky, úpravy, pořadí, import a export HTML. */
public class BookmarksActivity extends Activity {
    static final String EXTRA_URL = "url";
    static final String EXTRA_NEW_TAB = "new_tab";
    private static final int REQ_IMPORT = 1, REQ_EXPORT = 2;

    private Bookmarks db;
    private long folder = Bookmarks.ROOT;
    private LinearLayout list;
    private TextView title;
    private ImageView back;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        db = Bookmarks.get(this);
        db.quickAccess();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.RAL7015);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(8), dp(8), dp(4), dp(8));
        back = iconButton(R.drawable.ic_arrow_back, Ui.TEXT);
        back.setOnClickListener(v -> up());
        head.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        title = Ui.line(this, "Oblíbené", 24, Ui.TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setPadding(dp(8), 0, 0, 0);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        ImageView newFolder = iconButton(R.drawable.ic_create_new_folder, Ui.TEXT);
        newFolder.setOnClickListener(v -> askName("Nová složka", "", name -> {
            db.addFolder(folder, name);
            render();
        }));
        head.addView(newFolder, new LinearLayout.LayoutParams(dp(44), dp(44)));
        ImageView more = iconButton(R.drawable.ic_more_vert, Ui.TEXT);
        more.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setItems(new String[]{"Importovat z HTML (Firefox, Waterfox, Chrome…)", "Exportovat do HTML"}, (d, w) -> {
                    if (w == 0) {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                        startActivityForResult(i, REQ_IMPORT);
                    } else {
                        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("text/html").putExtra(Intent.EXTRA_TITLE, "oblibene-pekiweb.html");
                        startActivityForResult(i, REQ_EXPORT);
                    }
                }).show());
        head.addView(more, new LinearLayout.LayoutParams(dp(44), dp(44)));
        root.addView(head);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), 0, dp(12), dp(24));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        Ui.edgeToEdge(this, root);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::up);
        }
        render();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (folder != Bookmarks.ROOT) up();
        else super.onBackPressed();
    }

    private void up() {
        if (folder == Bookmarks.ROOT) {
            finish();
            return;
        }
        Bookmarks.Item f = db.byId(folder);
        folder = f == null ? Bookmarks.ROOT : f.parent;
        render();
    }

    private void render() {
        list.removeAllViews();
        Bookmarks.Item f = folder == Bookmarks.ROOT ? null : db.byId(folder);
        title.setText(f == null ? "Oblíbené" : f.title);
        List<Bookmarks.Item> items = db.list(folder);
        if (items.isEmpty()) {
            TextView empty = Ui.text(this, folder == Bookmarks.ROOT
                    ? "Zatím nic. Stránku přidáš hvězdičkou v menu (⋮). Záložky z jiného prohlížeče načteš přes ⋮ → Importovat."
                    : "Prázdná složka.", 14, Ui.TEXT_DIM);
            empty.setPadding(dp(8), dp(16), dp(8), 0);
            list.addView(empty);
            return;
        }
        for (Bookmarks.Item it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(12), dp(10), dp(12));
            row.setBackground(Ui.edged(BookmarksActivity.this, Ui.RAL7021, dp(16)));
            ImageView icon = new ImageView(this);
            Bitmap bmp = it.isFolder() ? null : db.icon(Uri.parse(it.url).getHost());
            if (bmp != null) {
                icon.setImageBitmap(bmp);
            } else {
                icon.setImageResource(db.isQuickAccess(it.id) ? R.drawable.ic_star_fill
                        : it.isFolder() ? R.drawable.ic_folder : R.drawable.ic_public);
                icon.setColorFilter(Ui.TEXT);
            }
            row.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(14), 0, dp(4), 0);
            texts.addView(Ui.line(this, it.title, 15, Ui.TEXT));
            if (!it.isFolder()) texts.addView(Ui.line(this, BrowserActivity.displayUrl(it.url), 12, Ui.TEXT_DIM));
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            row.setOnClickListener(v -> {
                if (it.isFolder()) {
                    folder = it.id;
                    render();
                } else {
                    open(it.url, false);
                }
            });
            row.setOnLongClickListener(v -> {
                actions(it);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(6);
            list.addView(row, lp);
        }
    }

    private void actions(Bookmarks.Item it) {
        List<String> labels = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (!it.isFolder()) {
            labels.add("Otevřít v novém panelu");
            acts.add(() -> open(it.url, true));
        }
        boolean quick = db.isQuickAccess(it.id);
        if (!quick) {
            labels.add("Upravit");
            acts.add(() -> edit(it));
            labels.add("Přesunout do složky");
            acts.add(() -> moveTo(it));
        }
        labels.add("Posunout výš");
        acts.add(() -> {
            db.move(it.id, -1);
            render();
        });
        labels.add("Posunout níž");
        acts.add(() -> {
            db.move(it.id, 1);
            render();
        });
        if (!quick) labels.add("Smazat");
        if (!quick) acts.add(() -> new AlertDialog.Builder(this)
                .setMessage(it.isFolder() ? "Smazat složku „" + it.title + "“ i s obsahem?" : "Smazat „" + it.title + "“?")
                .setPositiveButton("Smazat", (d, w) -> {
                    db.delete(it.id);
                    render();
                })
                .setNegativeButton("Zrušit", null)
                .show());
        new AlertDialog.Builder(this)
                .setTitle(it.title)
                .setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .show();
    }

    private void edit(Bookmarks.Item it) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText name = new EditText(this);
        name.setHint("Název");
        name.setText(it.title);
        name.setSingleLine(true);
        box.addView(name);
        EditText url = new EditText(this);
        if (!it.isFolder()) {
            url.setHint("Adresa");
            url.setText(it.url);
            url.setSingleLine(true);
            url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            box.addView(url);
        }
        new AlertDialog.Builder(this)
                .setTitle(it.isFolder() ? "Upravit složku" : "Upravit oblíbenou")
                .setView(box)
                .setPositiveButton("Uložit", (d, w) -> {
                    String u = it.isFolder() ? null : url.getText().toString().trim();
                    db.update(it.id, name.getText().toString().trim(), u, it.parent);
                    render();
                })
                .setNegativeButton("Zrušit", null)
                .show();
    }

    private void moveTo(Bookmarks.Item it) {
        List<Bookmarks.Item> folders = db.folders();
        List<Bookmarks.Item> targets = new ArrayList<>();
        for (Bookmarks.Item f : folders) if (f.id != it.id) targets.add(f);
        String[] names = new String[targets.size()];
        for (int i = 0; i < names.length; i++) names[i] = targets.get(i).title;
        new AlertDialog.Builder(this)
                .setTitle("Přesunout do")
                .setItems(names, (d, w) -> {
                    Bookmarks.Item cur = db.byId(it.id);
                    if (cur != null) db.update(cur.id, cur.title, cur.url, targets.get(w).id);
                    render();
                })
                .show();
    }

    private interface OnName {
        void set(String name);
    }

    private void askName(String title, String value, OnName on) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setSingleLine(true);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("OK", (d, w) -> {
                    String s = e.getText().toString().trim();
                    if (!s.isEmpty()) on.set(s);
                })
                .setNegativeButton("Zrušit", null)
                .show();
    }

    private void open(String url, boolean newTab) {
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_URL, url).putExtra(EXTRA_NEW_TAB, newTab));
        finish();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_IMPORT) {
            new Thread(() -> {
                String msg;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                    int added = db.importHtml(b.toString("UTF-8"), folder);
                    msg = added == 0 ? "V souboru nebyly žádné nové záložky" : "Importováno: " + added;
                } catch (Exception e) {
                    msg = "Soubor nejde načíst";
                }
                String m = msg;
                runOnUiThread(() -> {
                    Toast.makeText(this, m, Toast.LENGTH_LONG).show();
                    render();
                });
            }).start();
        } else if (req == REQ_EXPORT) {
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                out.write(db.exportHtml().getBytes(StandardCharsets.UTF_8));
                Toast.makeText(this, "Exportováno: " + db.count() + " oblíbených", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "Export se nepovedl", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private ImageView iconButton(int res, int color) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(color);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setClickable(true);
        return iv;
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
