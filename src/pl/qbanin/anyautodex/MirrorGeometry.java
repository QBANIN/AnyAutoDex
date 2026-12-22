package pl.qbanin.anyautodex;

import android.graphics.Rect;
import android.os.RemoteException;

/** Where the content rect goes: full-screen and card expansion, nav-bar skip, DeX touch size. */
final class MirrorGeometry {
    private MirrorGeometry() {}

    // a gap between the stable area and the screen's edge this small is only the margin (12 px
    // on the desktop head unit), not room for Android Auto's button (a column of 100 px, a band of
    // 88 px) or the other card (far wider); in a card, a gap this small at the top is that band
    private static final int MARGIN_DP = 32, CARD_BAND_DP = 128;

    static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static int navSkip(Rect r, boolean right, Rect stable, int dpi) {
        if (stable.isEmpty()) return right ? Math.round(80 * dpi / 160f) : 0;
        int margin = Math.round(MARGIN_DP * dpi / 160f);
        int column = right ? r.right - stable.right : stable.left - r.left;
        if (column > margin) return column;
        int band = stable.top - r.top;
        return right && band > margin ? band : 0;
    }

    static Rect fullScreen(Rect s, int screenW, int screenH, int dpi) {
        if (s.width() < screenW * 0.8f) return cardScreen(s, screenW, screenH, dpi);
        return new Rect(0, 0, screenW, screenH);
    }

    static Rect cardScreen(Rect s, int screenW, int screenH, int dpi) {
        int margin = Math.round(MARGIN_DP * dpi / 160f);
        int left = s.left, right = screenW - s.right;
        Rect r = new Rect(s);
        if (left <= margin) {
            r.left = 0;
            if (right > margin) r.right = s.right + left;
        }
        if (right <= margin) {
            r.right = screenW;
            if (left > margin) r.left = s.left - right;
        }
        if (screenH - s.bottom <= margin) r.bottom = screenH;
        if (s.top <= Math.round(CARD_BAND_DP * dpi / 160f)) r.top = 0;
        return r;
    }

    static int[] dexTouchSize(IDisplayService s, int fallbackW, int fallbackH) {
        try {
            int[] sz = s.inputSize();
            if (sz != null && sz.length >= 2 && sz[0] > 0 && sz[1] > 0) return sz;
        } catch (RemoteException ignored) {
            // fall through to the WFD size
        }
        return new int[]{fallbackW, fallbackH};
    }
}
