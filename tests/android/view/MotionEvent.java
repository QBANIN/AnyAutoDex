package android.view;

import java.util.HashMap;
import java.util.Map;

/** Plain-JVM stub: {@link #obtain} snapshots the first pointer's position. */
public final class MotionEvent {
    public static final int ACTION_DOWN = 0;
    public static final int ACTION_UP = 1;
    public static final int ACTION_MOVE = 2;
    public static final int ACTION_POINTER_DOWN = 5;
    public static final int ACTION_POINTER_UP = 6;
    public static final int ACTION_SCROLL = 8;
    public static final int ACTION_POINTER_INDEX_SHIFT = 8;
    public static final int TOOL_TYPE_FINGER = 1;
    public static final int TOOL_TYPE_MOUSE = 2;
    public static final int AXIS_VSCROLL = 26;
    public static final int AXIS_HSCROLL = 27;

    public static final class PointerProperties {
        public int id;
        public int toolType;
    }

    public static final class PointerCoords {
        public float x, y, pressure, size;
        private final Map<Integer, Float> axes = new HashMap<>();

        public void setAxisValue(int axis, float value) {
            axes.put(axis, value);
        }

        public float getAxisValue(int axis) {
            return axes.getOrDefault(axis, 0f);
        }
    }

    private final int action;
    private final float x, y;

    private MotionEvent(int action, float x, float y) {
        this.action = action;
        this.x = x;
        this.y = y;
    }

    public static MotionEvent obtain(long downTime, long eventTime, int action, int pointerCount,
                                     PointerProperties[] pointerProperties, PointerCoords[] history,
                                     int metaState, int buttonState, float xPrecision, float yPrecision,
                                     int deviceId, int edgeFlags, int source, int flags) {
        float x = history.length > 0 ? history[0].x : 0;
        float y = history.length > 0 ? history[0].y : 0;
        return new MotionEvent(action, x, y);
    }

    public static MotionEvent obtain(MotionEvent o) {
        return new MotionEvent(o.action, o.x, o.y);
    }

    public int getAction() {
        return action;
    }

    public float getX() {
        return x;
    }

    public float getY() {
        return y;
    }

    public void recycle() {
    }
}
