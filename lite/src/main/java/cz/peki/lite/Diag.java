package cz.peki.lite;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Diagnostika (No ads X, Prozkoumat místo) – jen v paměti aplikace, nic se neukládá ani neodesílá. */
final class Diag {
    private static final int MAX = 300;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

    private Diag() {
    }

    static synchronized void add(String s) {
        if (s == null || s.isEmpty()) return;
        if (s.length() > 4000) s = s.substring(0, 4000);
        lines.addLast(TIME.format(new Date()) + "  " + s);
        while (lines.size() > MAX) lines.removeFirst();
    }

    /** Nejnovější nahoře. */
    static synchronized String text() {
        StringBuilder b = new StringBuilder();
        java.util.Iterator<String> it = lines.descendingIterator();
        while (it.hasNext()) b.append(it.next()).append('\n');
        return b.toString();
    }

    static synchronized int size() {
        return lines.size();
    }

    static synchronized void clear() {
        lines.clear();
    }
}
