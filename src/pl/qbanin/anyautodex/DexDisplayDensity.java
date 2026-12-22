package pl.qbanin.anyautodex;

/** Pure density math for the DeX displays (no Android types, so {@code tools/test.sh} covers it). */
public final class DexDisplayDensity {

    private DexDisplayDensity() {
    }

    /**
     * The density a WFD (Wi-Fi Display) display gets when the system makes it: Android has no
     * density setter for such a display on Android 14+, so {@code WifiDisplayAdapter} derives
     * one from the smaller dimension ({@code DisplayDeviceInfo.setAssumedDensityForExternalDisplay}).
     * That is why a DPI setting cannot change a WFD display by itself: it only looks right
     * when the chosen resolution's height happens to imply the chosen density.
     */
    public static int assumedDpi(int width, int height) {
        int min = Math.min(width, height);
        return min > 0 ? min * 320 / 1080 : 0;
    }

    /**
     * Arguments for {@code IWindowManager.setForcedDisplayDensityForUser(int displayId,
     * int densityDpi, int userId)}: the DeX "Desktop" virtual display, the requested
     * density, the current user. This is the mechanism that actually scales the DeX UI
     * on One UI 7, where neither {@code setDisplaySize} nor {@code setDisplayDensity}
     * exists on {@code DisplayManagerGlobal} or {@code IDisplayManager} any more.
     */
    public static int[] forcedDensityArgs(int displayId, int dpi) {
        return new int[]{displayId, dpi, 0};
    }
}
