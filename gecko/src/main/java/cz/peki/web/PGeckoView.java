package cz.peki.web;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.MotionEvent;

import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.PanZoomController;

/**
 * GeckoView, která prohlížeči hlásí dotyky (tah od okraje, obnovení tažením) a při stisku
 * zjistí od Gecka, jestli je stránka pod prstem úplně nahoře (kvůli obnovení tažením dolů).
 */
public class PGeckoView extends GeckoView {
    interface TouchHook {
        void onTouch(MotionEvent ev);

        /** Výsledek pro ACTION_DOWN: smí se stránka obnovit tažením dolů? */
        void onPullAllowed(boolean allowed);
    }

    private TouchHook hook;

    public PGeckoView(Context c) {
        super(c);
        // pole formulářů jsou virtuální prvky – bez toho je Android nemusí poslat správci hesel
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_YES);
    }

    void setTouchHook(TouchHook h) {
        hook = h;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (hook != null) hook.onTouch(ev);
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN && hook != null && getSession() != null) {
            TouchHook h = hook;
            onTouchEventForDetailResult(ev).accept(d -> {
                if (d == null) {
                    h.onPullAllowed(false);
                    return;
                }
                boolean atTop = (d.scrollableDirections() & PanZoomController.SCROLLABLE_FLAG_TOP) == 0;
                boolean content = d.handledResult() == PanZoomController.INPUT_RESULT_HANDLED_CONTENT;
                h.onPullAllowed(atTop && !content);
            }, e -> h.onPullAllowed(false));
            return true;
        }
        return super.onTouchEvent(ev);
    }
}
