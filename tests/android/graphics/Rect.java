package android.graphics;

/** Plain-JVM stub: only what {@code Touch} reads from a {@link Rect}. */
public final class Rect {
    public int left, top, right, bottom;

    public Rect() {
    }

    public Rect(int left, int top, int right, int bottom) {
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
    }

    public boolean isEmpty() {
        return left >= right || top >= bottom;
    }

    public float exactCenterX() {
        return (left + right) / 2f;
    }

    public float exactCenterY() {
        return (top + bottom) / 2f;
    }

    public int width() {
        return right - left;
    }

    public int height() {
        return bottom - top;
    }
}
