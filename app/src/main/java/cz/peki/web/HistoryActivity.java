package cz.peki.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** Historie: hledání, klepnutí otevře, dlouhý stisk nabídne nový panel nebo smazání. */
public class HistoryActivity extends Activity {
    static final String EXTRA_URL = "url";
    static final String EXTRA_NEW_TAB = "new_tab";

    private HistoryDb db;
    private LinearLayout list;
    private EditText search;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        db = HistoryDb.get(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.RAL7015);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(8), dp(4), dp(8));
        head.addView(Ui.text(this, "Historie", 22, Ui.TEXT), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView clear = Ui.text(this, "Vymazat vše", 14, Ui.WARN);
        clear.setPadding(dp(12), dp(10), dp(12), dp(10));
        clear.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Smazat celou historii?")
                .setPositiveButton("Smazat", (d, w) -> {
                    db.clear();
                    reload();
                })
                .setNegativeButton("Zrušit", null)
                .show());
        head.addView(clear);
        head.addView(Ui.iconButton(this, "✕", v -> finish()));
        root.addView(head);

        search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(15);
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.TEXT_DIM);
        search.setHint("Hledat v historii");
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setBackground(Ui.edged(HistoryActivity.this, Ui.RAL7021, dp(20)));
        search.setPadding(dp(16), dp(10), dp(16), dp(10));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                reload();
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(dp(12), 0, dp(12), dp(8));
        root.addView(search, slp);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), 0, dp(12), dp(16));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
        Ui.edgeToEdge(this, root);
        reload();
    }

    private void reload() {
        list.removeAllViews();
        List<HistoryDb.Entry> entries = db.recent(search.getText().toString(), 500);
        if (entries.isEmpty()) {
            TextView empty = Ui.text(this, "Nic tu není.", 14, Ui.TEXT_DIM);
            empty.setPadding(dp(8), dp(16), 0, 0);
            list.addView(empty);
            return;
        }
        String lastDay = null;
        for (HistoryDb.Entry e : entries) {
            String day = DateUtils.formatDateTime(this, e.last, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_WEEKDAY);
            if (!day.equals(lastDay)) {
                TextView h = Ui.text(this, day, 13, Ui.TEXT_DIM);
                h.setPadding(dp(8), dp(14), 0, dp(4));
                list.addView(h);
                lastDay = day;
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(14), dp(8), dp(14), dp(8));
            row.setBackground(Ui.edged(HistoryActivity.this, Ui.RAL7021, dp(12)));
            String title = e.title == null || e.title.isEmpty() ? BrowserActivity.displayUrl(e.url) : e.title;
            row.addView(Ui.line(this, title, 15, Ui.TEXT));
            row.addView(Ui.line(this, BrowserActivity.displayUrl(e.url), 12, Ui.TEXT_DIM));
            row.setOnClickListener(v -> open(e.url, false));
            row.setOnLongClickListener(v -> {
                PopupMenu pm = new PopupMenu(this, v);
                pm.getMenu().add(0, 1, 0, "Otevřít v novém panelu");
                pm.getMenu().add(0, 2, 0, "Smazat z historie");
                pm.setOnMenuItemClickListener(item -> {
                    if (item.getItemId() == 1) {
                        open(e.url, true);
                    } else {
                        db.delete(e.url);
                        reload();
                    }
                    return true;
                });
                pm.show();
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(6);
            list.addView(row, lp);
        }
    }

    private void open(String url, boolean newTab) {
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_URL, url).putExtra(EXTRA_NEW_TAB, newTab));
        finish();
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
