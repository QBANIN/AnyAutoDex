package pl.qbanin.anyautodex;

/**
 * Pure spike logic for PRIV-298: what can move / resize / type into a DeX
 * freeform window from a shell-uid (Shizuku) context, and how to tell.
 * No Android types, so it compiles and tests on a plain JVM (tools/test.sh).
 *
 * <p>Measured on SM-S938B / Android 15 (see docs/dex-spike.md): the DeX UI
 * lives on display 2 (1920x1080, 240 dpi), not on the "Desktop" virtual
 * display (1600x900) nor on the CarAppService display. A DeX task's bounds
 * are read from {@code dumpsys activity activities} (the {@code mBounds}
 * line after its {@code Task{...}} line). {@code cmd activity task resize}
 * (the shell form of {@code IActivityTaskManager.resizeTask}) moved and
 * resized a freeform window exactly; caption / corner drags at the tested
 * points did not, while the DeX keyguard was up.
 */
public final class DexSpike {
    private DexSpike() {}

    /** Minimum px change that counts as a move / resize (finger jitter). */
    public static final int SLOP_PX = 20;
    /** Caption drag offset from the window top, as in {@code Dex.snapWindow}. */
    public static final int CAPTION_MIN_PX = 10;
    public static final int CAPTION_MAX_PX = 40;
    /** Inset from a corner when grabbing it (the tested corner point). */
    public static final int CORNER_INSET_PX = 6;

    private static final java.util.regex.Pattern BOUNDS_RE = java.util.regex.Pattern.compile(
            "^\\s*([-\\d]+)\\s*,\\s*([-\\d]+)\\s*-\\s*([-\\d]+)\\s*,\\s*([-\\d]+)");
    private static final java.util.regex.Pattern BOUNDS_PLAIN_RE = java.util.regex.Pattern.compile(
            "^\\s*([-\\d]+)\\s*,\\s*([-\\d]+)\\s*,\\s*([-\\d]+)\\s*,\\s*([-\\d]+)");

    /** "left, top - right, bottom" (Rect) or "left,top,right,bottom" -&gt; {l,t,r,b}, or null. */
    public static int[] parseBounds(String text) {
        if (text == null) return null;
        java.util.regex.Matcher m = BOUNDS_RE.matcher(text);
        boolean found = m.find();
        if (!found) {
            m = BOUNDS_PLAIN_RE.matcher(text);
            found = m.find();
        }
        if (!found) return null;
        try {
            return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4))};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Bounds of the first freeform task for {@code pkg} in a dumpsys dump. */
    public static int[] freeformBounds(String dump, String pkg) {
        if (dump == null || pkg == null) return null;
        String[] lines = dump.split("\n");
        for (int i = 0; i < lines.length; i++) {
            // Boundary after the package: "pkg U=" / "pkg " — "pkg2" must not match.
            if (!lines[i].contains("Task{") || !lines[i].contains("mode=freeform")) continue;
            if (!lines[i].contains(":" + pkg + " ") && !lines[i].endsWith(":" + pkg)) continue;
            for (int j = i + 1; j < Math.min(lines.length, i + 7); j++) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("mBounds=Rect\\(([^)]+)\\)").matcher(lines[j]);
                if (m.find()) return parseBounds(m.group(1));
            }
        }
        return null;
    }

    /** Task id from a {@code Task{... #8925 ...}} line, or -1. */
    public static int parseTaskId(String line) {
        if (line == null) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("#(\\d+)").matcher(line);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    /** {x, y} to grab a window's caption: centre x, a few px below the top. */
    public static int[] captionPoint(int[] bounds) {
        if (bounds == null || bounds.length < 4) return null;
        int height = bounds[3] - bounds[1];
        int y = bounds[1] + Math.min(CAPTION_MAX_PX, Math.max(CAPTION_MIN_PX, height / 4));
        return new int[]{bounds[0] + (bounds[2] - bounds[0]) / 2, y};
    }

    /** {x, y} to grab a window's bottom-right corner, inset a few px. */
    public static int[] cornerPoint(int[] bounds) {
        if (bounds == null || bounds.length < 4) return null;
        return new int[]{bounds[2] - CORNER_INSET_PX, bounds[3] - CORNER_INSET_PX};
    }

    /** {@code cmd activity task resize} - the shell form of resizeTask. */
    public static String resizeCmd(int taskId, int[] bounds) {
        if (taskId < 0 || bounds == null || bounds.length < 4) return null;
        return "cmd activity task resize " + taskId + " " + bounds[0] + " " + bounds[1]
                + " " + bounds[2] + " " + bounds[3];
    }

    public static String swipeCmd(int displayId, int x1, int y1, int x2, int y2, int durationMs) {
        return "input -d " + displayId + " swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + durationMs;
    }

    public static String tapCmd(int displayId, int x, int y) {
        return "input -d " + displayId + " tap " + x + " " + y;
    }

    /** {@code input text} handles ASCII only; Polish letters need UHID or ACTION_SET_TEXT. */
    public static boolean isAsciiOnly(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c > 0x7e) return false;
        }
        return true;
    }

    /** Escapes for {@code input text} itself: % -&gt; %%, space -&gt; %s. Null when non-ASCII. */
    public static String escapeInputText(String text) {
        if (!isAsciiOnly(text)) return null;
        return text.replace("%", "%%").replace(" ", "%s");
    }

    /** {@code input -d id text '<escaped>'}; single-quoted so shell metacharacters
     *  ({@code ; $ & ' …}) cannot inject. Null when empty or non-ASCII. */
    public static String textCmd(int displayId, String text) {
        String escaped = escapeInputText(text);
        if (escaped == null || escaped.isEmpty()) return null;
        return "input -d " + displayId + " text '" + escaped.replace("'", "'\\''") + "'";
    }

    public static boolean moved(int[] before, int[] after) {
        if (before == null || after == null || before.length < 4 || after.length < 4) return false;
        return Math.abs(before[0] - after[0]) >= SLOP_PX || Math.abs(before[1] - after[1]) >= SLOP_PX;
    }

    public static boolean resized(int[] before, int[] after) {
        if (before == null || after == null || before.length < 4 || after.length < 4) return false;
        return Math.abs((before[2] - before[0]) - (after[2] - after[0])) >= SLOP_PX
                || Math.abs((before[3] - before[1]) - (after[3] - after[1])) >= SLOP_PX;
    }
}
