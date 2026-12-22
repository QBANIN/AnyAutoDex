package pl.qbanin.anyautodex;

import android.graphics.Rect;
import android.os.RemoteException;

/** Pointer clamping and the DeX touch size (content-rect geometry lives in ContentRect). */
final class MirrorGeometry {
    private MirrorGeometry() {}

    static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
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

    /** The stream's actual size (the WFD display's logical size), falling back to the
     *  configurable dexW/dexH when the service does not know it yet (-1, -1). */
    static int[] dexStreamSize(IDisplayService s, int fallbackW, int fallbackH) {
        try {
            int[] sz = s.streamSize();
            if (sz != null && sz.length >= 2 && sz[0] > 0 && sz[1] > 0) return sz;
        } catch (RemoteException ignored) {
            // fall through to the WFD size
        }
        return new int[]{fallbackW, fallbackH};
    }

    /**
     * Full screen in a card (Android Auto's split screen, the app beside a media card): the card's
     * stable area leaves out the band at the top where Android Auto's button floats, which showed
     * as a black band above the app (issue #13). The app goes up through that band and out to the
     * screen's edges, like the full-width view: a side goes out where the gap is just the margin,
     * the top where it is just the button's band. Toward the other card the card reaches as far
     * past its stable area as it does at the screen's edge (12 px on the desktop head unit, where
     * Google Maps' card ends too).
     */
    static Rect cardScreen(Rect s, int screenW, int screenH, int dpi) {
        int[] r = ContentRect.cardScreen(
                new int[]{s.left, s.top, s.right, s.bottom}, screenW, screenH, dpi);
        return new Rect(r[0], r[1], r[2], r[3]);
    }

    /**
     * The setting "Full screen in the car": the app gets the whole surface, edge to edge, the way
     * Google Maps draws its map. The stable area leaves a margin all round (12 px on the desktop
     * head unit, plus the band Android Auto keeps for Apps and Back), which showed as a black frame.
     * The buttons float over the app while shown and hide by themselves, and Android Auto rounds the
     * surface's corners. Fixed, so the app never jumps when the buttons show and hide. In a
     * dashboard or launcher card see {@link #cardScreen}.
     */
    static Rect fullScreen(Rect s, int screenW, int screenH, int dpi) {
        int[] r = ContentRect.fullScreen(
                new int[]{s.left, s.top, s.right, s.bottom}, screenW, screenH, dpi);
        return new Rect(r[0], r[1], r[2], r[3]);
    }

    /**
     * How far below the top of the view the navigation bar's buttons start, so that Android Auto's
     * own button (it floats over the full-width view) doesn't cover one. The stable area leaves room
     * for it: a column down one side with the button at its top (Android Auto 18.1: the left), or a
     * band across the top with the button at the right (18.0). The buttons start below a column on
     * the bar's side (the button is round: as tall as the column is wide), and on the right below
     * the band. Without full screen the view is the stable area, which the button stays out of.
     */
    static int navSkip(Rect r, boolean right, Rect stable, int dpi) {
        return ContentRect.navSkip(stable.isEmpty(),
                new int[]{stable.left, stable.top, stable.right, stable.bottom},
                new int[]{r.left, r.top, r.right, r.bottom}, right, dpi);
    }
}
