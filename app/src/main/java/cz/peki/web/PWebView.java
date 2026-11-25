package cz.peki.web;

import android.content.Context;
import android.webkit.WebView;

/** WebView, který hlásí přetažení přes horní okraj stránky (pro „obnovit tažením dolů“). */
public class PWebView extends WebView {
    /** Poslední pokus o rolování nad začátek stránky (čas v ms), 0 = ne. */
    long overscrollTop;

    public PWebView(Context c) {
        super(c);
    }

    @Override
    protected void onOverScrolled(int scrollX, int scrollY, boolean clampedX, boolean clampedY) {
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY);
        if (clampedY && scrollY <= 0) overscrollTop = System.currentTimeMillis();
    }
}
