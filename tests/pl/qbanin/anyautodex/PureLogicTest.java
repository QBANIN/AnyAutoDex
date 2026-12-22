package pl.qbanin.anyautodex;

import java.util.Arrays;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.HashSet;
import java.util.Set;

/**
 * Plain-JVM tests for the Android-free logic extracted into {@link Version}, {@link DexLabels},
 * {@link StretchRules}, {@link DragStart} and {@link RtpPacket}. No JUnit: run by {@code tools/test.sh}
 * ({@code ./build.sh test}), so a broken {@code compare("0.10", "0.9")} fails the build instead
 * of silently passing. Exits non-zero when any check fails.
 */
public final class PureLogicTest {
    private static int checks;
    private static int failures;

    public static void main(String[] args) {
        version();
        dexLabels();
        stretchRules();
        rtpPacket();
        groupTitles();
        fitMap();
        dragStart();
        floatingDexLogic();
        dexDisplayDensity();
        if (failures > 0) {
            System.out.println(failures + " of " + checks + " checks FAILED");
            System.exit(1);
        }
        System.out.println("All " + checks + " checks passed");
    }

    // ---- Version ----

    private static void version() {
        // The sanity check from the issue: numeric, not lexicographic.
        check(Version.compare("0.10", "0.9") > 0, "compare 0.10 > 0.9");
        check(Version.compare("0.9", "0.10") < 0, "compare 0.9 < 0.10");
        eq(0, Version.compare("0.28", "0.28"), "compare equal");
        check(Version.compare("1.0", "0.99") > 0, "compare 1.0 > 0.99");
        check(Version.compare("1.0.1", "1.0") > 0, "compare extra segment > missing");
        eq(0, Version.compare("1.0", "1.0.0"), "compare missing segment is 0");
        check(Version.compare("0.10", "0.10.1") < 0, "compare 0.10 < 0.10.1");
        eq(10, Version.num("10"), "num plain");
        eq(10, Version.num("10-beta"), "num leading digits only");
        eq(12, Version.num("12x34"), "num stops at first non-digit");
        eq(12, Version.num("0012"), "num leading zeros");
        eq(0, Version.num("x"), "num no digits");
        eq(0, Version.num(""), "num empty");
    }

    // ---- DexLabels ----

    private static void dexLabels() {
        eq("DeX off", DexLabels.label(DexLabels.OFF, 0), "label OFF");
        eq("DeX off", DexLabels.label(DexLabels.OFF, DexLabels.ERR_TIMEOUT), "label OFF ignores reason");
        eq("Starting DeX… may take ~30 s", DexLabels.label(DexLabels.STARTING, 0), "label STARTING");
        eq("DeX running", DexLabels.label(DexLabels.ACTIVE, 0), "label ACTIVE");
        eq("Shizuku isn't running", DexLabels.label(DexLabels.ERROR, DexLabels.ERR_NO_SHIZUKU), "label no Shizuku");
        eq("Allow AnyAuto in Shizuku", DexLabels.label(DexLabels.ERROR, DexLabels.ERR_SHIZUKU_NOT_ALLOWED), "label no permission");
        eq("This phone has no Samsung DeX", DexLabels.label(DexLabels.ERROR, DexLabels.ERR_DEX_UNSUPPORTED), "label unsupported");
        eq("DeX didn't start (60 s)", DexLabels.label(DexLabels.ERROR, DexLabels.ERR_TIMEOUT), "label timeout");
        eq("WFD port busy", DexLabels.label(DexLabels.ERROR, DexLabels.ERR_WFD_PORT_BUSY), "label port busy");
        eq("DeX video stream failed", DexLabels.label(DexLabels.ERROR, DexLabels.ERR_STREAM_FAILED), "label stream failed");
        eq("DeX video stream failed", DexLabels.label(DexLabels.ERROR, 99), "label unknown reason");
        eq("DeX didn't start (60 s)", DexLabels.label(99, DexLabels.ERR_TIMEOUT), "label unknown state uses reason");

        eq(null, DexLabels.actionLabel(DexLabels.OFF, DexLabels.ERR_NO_SHIZUKU), "action OFF");
        eq(null, DexLabels.actionLabel(DexLabels.STARTING, 0), "action STARTING");
        eq(null, DexLabels.actionLabel(DexLabels.ACTIVE, 0), "action ACTIVE");
        eq("Open Shizuku", DexLabels.actionLabel(DexLabels.ERROR, DexLabels.ERR_NO_SHIZUKU), "action no Shizuku");
        eq("Open Shizuku", DexLabels.actionLabel(DexLabels.ERROR, DexLabels.ERR_SHIZUKU_NOT_ALLOWED), "action no permission");
        eq(null, DexLabels.actionLabel(DexLabels.ERROR, DexLabels.ERR_DEX_UNSUPPORTED), "action unsupported has no button");
        eq("Retry", DexLabels.actionLabel(DexLabels.ERROR, DexLabels.ERR_TIMEOUT), "action timeout");
        eq("Retry", DexLabels.actionLabel(DexLabels.ERROR, DexLabels.ERR_STREAM_FAILED), "action stream failed");
        eq("Retry", DexLabels.actionLabel(DexLabels.ERROR, DexLabels.ERR_WFD_PORT_BUSY), "action port busy");
        eq("Retry", DexLabels.actionLabel(DexLabels.ERROR, 99), "action unknown reason");
    }

    // ---- StretchRules ----

    private static void stretchRules() {
        check(!StretchRules.byApp(34), "byApp Android 14");
        check(StretchRules.byApp(35), "byApp Android 15");
        check(!StretchRules.byApp(36), "byApp Android 16");
        check(!StretchRules.available(34), "available Android 14");
        check(StretchRules.available(35), "available Android 15");
        check(StretchRules.available(36), "available Android 16");

        Set<String> stretched = new HashSet<>(Arrays.asList("a", "b", "c"));
        Set<String> want = new HashSet<>(Arrays.asList("b"));
        eq(new HashSet<>(Arrays.asList("a", "c")), StretchRules.pendingRemoval(stretched, want),
                "pendingRemoval drops wanted");
        eq(new HashSet<>(Arrays.asList("a", "b", "c")), stretched, "pendingRemoval keeps input");
        eq(new HashSet<>(Arrays.asList("a", "b", "c")),
                StretchRules.pendingRemoval(stretched, new HashSet<>()), "pendingRemoval empty want");
        eq(new HashSet<>(), StretchRules.pendingRemoval(stretched, stretched), "pendingRemoval all wanted");
        eq(new HashSet<>(), StretchRules.pendingRemoval(new HashSet<>(), want), "pendingRemoval none stretched");
    }

    // ---- RtpPacket ----

    private static void rtpPacket() {
        // payloadOffset
        eq(-1, RtpPacket.payloadOffset(datagram(0x80, 11), 0, 11), "payloadOffset too short");
        eq(12, RtpPacket.payloadOffset(datagram(0x80, 12), 0, 12), "payloadOffset no CSRC");
        eq(20, RtpPacket.payloadOffset(datagram(0x82, 20), 0, 20), "payloadOffset 2 CSRC");
        byte[] shifted = new byte[30];
        Arrays.fill(shifted, (byte) 0x80);
        shifted[5] = (byte) 0x81; // one CSRC, datagram starts at offset 5
        eq(5 + 12 + 4, RtpPacket.payloadOffset(shifted, 5, 25), "payloadOffset respects off");

        // padding: P=0 must ignore the last byte (the SSRC's 0xEF regression)
        byte[] noPad = datagram(0x80, 20);
        noPad[19] = (byte) 0xEF;
        eq(0, RtpPacket.padding(noPad, 0, 20), "padding P=0 ignores last byte");
        byte[] padded = datagram((byte) (0x80 | 0x20), 20);
        padded[19] = 3;
        eq(3, RtpPacket.padding(padded, 0, 20), "padding P set reads last byte");
        eq(0, RtpPacket.padding(datagram(0x80, 0), 0, 0), "padding empty");

        // payloadLength
        eq(8, RtpPacket.payloadLength(datagram(0x80, 20), 0, 20), "payloadLength plain");
        eq(8, RtpPacket.payloadLength(datagram(0x81, 24), 0, 24), "payloadLength with CSRC");
        byte[] padded23 = datagram((byte) (0x80 | 0x20), 23);
        padded23[22] = 3;
        eq(8, RtpPacket.payloadLength(padded23, 0, 23), "payloadLength subtracts padding");
        eq(0, RtpPacket.payloadLength(datagram(0x80, 11), 0, 11), "payloadLength too short");

        // isTsPayload
        byte[] ts = tsChunk(0x1011, 0x10);
        eq(true, RtpPacket.isTsPayload(ts, 0, RtpPacket.TS_CHUNK), "isTsPayload sync chunk");
        eq(false, RtpPacket.isTsPayload(ts, 0, RtpPacket.TS_CHUNK - 1), "isTsPayload partial chunk");
        byte[] notTs = tsChunk(0x1011, 0x10);
        notTs[0] = 0x48;
        eq(false, RtpPacket.isTsPayload(notTs, 0, RtpPacket.TS_CHUNK), "isTsPayload no sync");

        // tsPid
        eq(RtpPacket.VIDEO_PID, RtpPacket.tsPid(tsChunk(0x1011, 0x10), 0), "tsPid video");
        eq(0x1100, RtpPacket.tsPid(tsChunk(0x1100, 0x10), 0), "tsPid C0 metadata");
        eq(RtpPacket.VIDEO_PID, RtpPacket.tsPid(tsChunk(0x1011, 0x10, true), 0),
                "tsPid masks payload-unit-start bit");
        eq(-1, RtpPacket.tsPid(notTs, 0), "tsPid no sync");

        // tsPayloadOffset
        eq(4, RtpPacket.tsPayloadOffset(tsChunk(0x1011, 0x10), 0), "tsPayloadOffset AFC=1");
        eq(-1, RtpPacket.tsPayloadOffset(tsChunk(0x1011, 0x00), 0), "tsPayloadOffset AFC=0");
        eq(-1, RtpPacket.tsPayloadOffset(tsChunk(0x1011, 0x20), 0), "tsPayloadOffset AFC=2");
        eq(15, RtpPacket.tsPayloadOffset(tsChunk(0x1011, 0x30, 10), 0), "tsPayloadOffset AFC=3");
        eq(RtpPacket.TS_CHUNK, RtpPacket.tsPayloadOffset(tsChunk(0x1011, 0x30, 183), 0),
                "tsPayloadOffset AFC=3 leaves empty payload");
        eq(-1, RtpPacket.tsPayloadOffset(tsChunk(0x1011, 0x30, 184), 0),
                "tsPayloadOffset AFC=3 eats the chunk");
        eq(-1, RtpPacket.tsPayloadOffset(notTs, 0), "tsPayloadOffset no sync");
    }

    /** A zero-filled datagram of the given length with the given first byte. */
    private static byte[] datagram(int firstByte, int len) {
        byte[] d = new byte[len];
        if (len > 0) d[0] = (byte) firstByte;
        return d;
    }

    /** A 188-byte TS chunk with sync byte, PID and adaptation-field control byte. */
    private static byte[] tsChunk(int pid, int byte3) {
        return tsChunk(pid, byte3, 0);
    }

    private static byte[] tsChunk(int pid, int byte3, int adaptationLength) {
        byte[] c = new byte[RtpPacket.TS_CHUNK];
        c[0] = 0x47;
        c[1] = (byte) (pid >> 8);
        c[2] = (byte) pid;
        c[3] = (byte) byte3;
        c[4] = (byte) adaptationLength;
        return c;
    }

    /** Same as {@link #tsChunk(int, int)} but with the payload-unit-start bit set in byte 1. */
    private static byte[] tsChunk(int pid, int byte3, boolean payloadUnitStart) {
        byte[] c = tsChunk(pid, byte3);
        if (payloadUnitStart) c[1] |= 0x40;
        return c;
    }


    // ---- DragStart ----
    // A drag with no finger position of its own (the car's SurfaceCallback) starts
    // at the last tap until another tap replaces it or it is cleared, and the grip
    // follows the window as the drag moves it.
    private static void dragStart() {
        DragStart d = new DragStart();
        check(!d.has(), "no tap recorded has no grip");
        d.record(100f, 200f);
        check(d.has(), "a recorded tap is the grip");
        eq(100f, d.x(), "recorded tap x");
        eq(200f, d.y(), "recorded tap y");
        d.move(30f, -20f);
        eq(130f, d.x(), "grip follows the window x");
        eq(180f, d.y(), "grip follows the window y");
        d.move(0f, 0f);
        eq(130f, d.x(), "a zero move keeps the grip");
        d.record(300f, 400f);
        check(d.has(), "a new tap replaces the old one");
        eq(300f, d.x(), "replaced tap x");
        eq(400f, d.y(), "replaced tap y");
        d.clear();
        check(!d.has(), "clear forgets the tap");
        d.move(10f, 10f);
        check(!d.has(), "moving without a tap records nothing");
    }

    private static void eq(float expected, float actual, String name) {
        checks++;
        if (Float.compare(expected, actual) != 0) {
            failures++;
            System.out.println("FAIL: " + name + " — expected <" + expected + ">, got <" + actual + ">");
        }
    }

    // ---- Settings group titles (PRIV-82) ----
    // The collapsible advanced headers sit next to a chevron with 8 dp of
    // padding, leaving ~248 dp at 14 sp on a 320 dp screen: a title that
    // outgrows that wraps to a second line. Keep every such title (and the
    // 17 sp group titles at 288 dp) on one line, in both locales.

    private static void groupTitles() {
        checkTitle("res/values/strings.xml", "settings_advanced_dex_display_fmt", 30, 4);
        checkTitle("res/values/strings.xml", "settings_group_input", 36, -1);
        checkTitle("res/values-pl/strings.xml", "settings_advanced_dex_display_fmt", 32, 4);
        checkTitle("res/values-pl/strings.xml", "settings_group_input", 36, -1);
        checkTitle("res/values-pl/strings.xml", "settings_group_privacy", 26, -1);
        checkTitle("res/values-pl/strings.xml", "settings_finish_setup", 24, -1);
        checkTitle("res/values-pl/strings.xml", "settings_updates_support", 24, -1);
    }

    private static void checkTitle(String path, String name, int maxChars, int count) {
        String xml;
        try {
            xml = Files.readString(Path.of(path));
        } catch (Exception e) {
            check(false, name + " in " + path + " (unreadable: " + e.getMessage() + ")");
            return;
        }
        Matcher m = Pattern.compile("<string name=\"" + Pattern.quote(name) + "\">([^<]*)</string>")
                .matcher(xml);
        if (!m.find()) {
            check(false, name + " present in " + path);
            return;
        }
        String value = count >= 0 ? m.group(1).replace("%1$d", Integer.toString(count)) : m.group(1);
        check(value.length() <= maxChars,
                name + " in " + path + " fits one line (" + value.length() + " <= " + maxChars + "): " + value);
    }
    // ---- FitMap ----
    private static void fitMap() {
        // Real S23 case: 2142x1080 preview, 1280x800 stream, 1600x900 DeX
        // logical display. The 16:9 desktop letterboxes 40 stream px top and
        // bottom, so the old linear map landed taps ~39 display px high.
        check(Math.abs(FitMap.mapX(82, 2142, 1080, 1280, 800, 1600, 900) - 61.2f) < 1,
                "fit x: icon tap keeps x (" + FitMap.mapX(82, 2142, 1080, 1280, 800, 1600, 900) + ")");
        check(Math.abs(FitMap.mapY(117, 2142, 1080, 1280, 800, 1600, 900) - 58.3f) < 1,
                "fit y undoes letterbox (117 -> ~58, not 97.5): "
                        + FitMap.mapY(117, 2142, 1080, 1280, 800, 1600, 900));
        check(Math.abs(FitMap.mapY(895, 2142, 1080, 1280, 800, 1600, 900) - 778.7f) < 1,
                "fit y: dialog OK tap maps to ~779, not 746: "
                        + FitMap.mapY(895, 2142, 1080, 1280, 800, 1600, 900));
        // Taps in the letterbox bars clamp to the edge.
        check(FitMap.mapY(10, 2142, 1080, 1280, 800, 1600, 900) == 0, "fit y clamps letterbox bar");
        // Stream matching the target aspect: identity when view == stream.
        check(Math.abs(FitMap.mapY(500, 1600, 900, 1600, 900, 1600, 900) - 500f) < 1, "fit identity y same aspect");
        check(Math.abs(FitMap.mapX(800, 1600, 900, 1600, 900, 1600, 900) - 800f) < 1, "fit identity x same aspect");
        // Stream wider than the target: pillarbox instead, x undoes the offset.
        check(Math.abs(FitMap.mapX(1000, 2000, 1000, 2000, 1000, 1600, 900) - 800f) < 1,
                "fit x undoes pillarbox (" + FitMap.mapX(1000, 2000, 1000, 2000, 1000, 1600, 900) + ")");
        check(FitMap.mapX(0, 0, 1080, 1280, 800, 1600, 900) == 0, "fit returns 0 on bad size");
        // affine: the Touch form of the same map — points via p*s+o, deltas via s alone.
        // Car case: 1678x853 content, 1774x853 stream, 1920x1080 Desktop display.
        float[] f = FitMap.affine(1678, 853, 1774, 853, 1920, 1080);
        for (float px : new float[]{0f, 400f, 836f, 1677f}) {
            check(Math.abs(Math.max(0f, Math.min(1919f, px * f[0] + f[1]))
                    - FitMap.mapX(px, 1678, 853, 1774, 853, 1920, 1080)) < 2,
                    "affine x matches mapX at " + px);
            check(Math.abs(Math.max(0f, Math.min(1079f, px * f[2] + f[3]))
                    - FitMap.mapY(px, 1678, 853, 1774, 853, 1920, 1080)) < 2,
                    "affine y matches mapY at " + px);
        }
        check(f[1] < -100 && Math.abs(f[3]) < 1, "affine carries the pillarbox shift in x only: ox=" + f[1] + " oy=" + f[3]);
        float[] id = FitMap.affine(1600, 900, 1600, 900, 1600, 900);
        check(id[0] == 1f && id[1] == 0f && id[2] == 1f && id[3] == 0f, "affine identity when all sizes match");
        float[] bad = FitMap.affine(0, 853, 1774, 853, 1920, 1080);
        check(bad[0] == 1f && bad[1] == 0f && bad[2] == 1f && bad[3] == 0f, "affine identity on bad size");
    }

    // ---- FloatingDexLogic ----

    private static void floatingDexLogic() {
        eq(FloatingDexLogic.LABEL_START, FloatingDexLogic.dexRowLabelKind(DexLabels.OFF, 0), "floating: OFF -> start");
        eq(FloatingDexLogic.LABEL_STOP, FloatingDexLogic.dexRowLabelKind(DexLabels.ACTIVE, 0), "floating: ACTIVE -> stop");
        eq(FloatingDexLogic.LABEL_ACTION, FloatingDexLogic.dexRowLabelKind(DexLabels.ERROR, DexLabels.ERR_NO_SHIZUKU), "floating: ERROR shizuku -> action");
        eq(FloatingDexLogic.LABEL_ACTION, FloatingDexLogic.dexRowLabelKind(DexLabels.ERROR, DexLabels.ERR_TIMEOUT), "floating: ERROR timeout -> action");
        eq(FloatingDexLogic.LABEL_UNSUPPORTED, FloatingDexLogic.dexRowLabelKind(DexLabels.ERROR, DexLabels.ERR_DEX_UNSUPPORTED), "floating: unsupported -> disabled label");
        eq(FloatingDexLogic.LABEL_START, FloatingDexLogic.dexRowLabelKind(DexLabels.STARTING, 0), "floating: STARTING -> start label");

        check(FloatingDexLogic.dexRowEnabled(DexLabels.OFF, 0, false), "floating: OFF row enabled");
        check(!FloatingDexLogic.dexRowEnabled(DexLabels.STARTING, 0, false), "floating: STARTING row disabled");
        check(!FloatingDexLogic.dexRowEnabled(DexLabels.OFF, 0, true), "floating: busy row disabled");
        check(!FloatingDexLogic.dexRowEnabled(DexLabels.ERROR, DexLabels.ERR_DEX_UNSUPPORTED, false), "floating: unsupported row disabled");
        check(FloatingDexLogic.dexRowEnabled(DexLabels.ERROR, DexLabels.ERR_NO_SHIZUKU, false), "floating: ERROR action row enabled");
        check(FloatingDexLogic.starting(DexLabels.STARTING, false) && FloatingDexLogic.starting(DexLabels.OFF, true)
                && !FloatingDexLogic.starting(DexLabels.ACTIVE, false), "floating: starting = STARTING or busy");

        check(FloatingDexLogic.snapToLeft(0.49f), "floating: snap left below midpoint");
        check(!FloatingDexLogic.snapToLeft(0.5f) && !FloatingDexLogic.snapToLeft(0.99f), "floating: snap right at/above midpoint");
        check(FloatingDexLogic.hasSavedPosition(0f, 0f) && FloatingDexLogic.hasSavedPosition(1f, 1f), "floating: saved bounds valid");
        check(!FloatingDexLogic.hasSavedPosition(-1f, 0.5f) && !FloatingDexLogic.hasSavedPosition(0.5f, 1.01f), "floating: sentinel / out-of-range not saved");
        eq(0f, FloatingDexLogic.clampFraction(-0.2f), "floating: clamp low");
        eq(1f, FloatingDexLogic.clampFraction(1.2f), "floating: clamp high");
        eq(0.5f, FloatingDexLogic.clampFraction(0.5f), "floating: clamp keeps value");
    }
    // ---- DexDisplayDensity ----

    private static void dexDisplayDensity() {
        // The formula Android applies to a WFD display (measured on One UI 7:
        // 1280x800 came up at 237 dpi, 800 * 320 / 1080).
        eq(237, DexDisplayDensity.assumedDpi(1280, 800), "dex density: assumed for 1280x800");
        eq(320, DexDisplayDensity.assumedDpi(1920, 1080), "dex density: assumed for 1920x1080 is 320");
        eq(0, DexDisplayDensity.assumedDpi(0, 0), "dex density: assumed for no size");
        eq(0, DexDisplayDensity.assumedDpi(-1, 800), "dex density: assumed for negative size");
        int[] args = DexDisplayDensity.forcedDensityArgs(2, 320);
        eq(3, args.length, "dex density: forcedDensityArgs length");
        eq(2, args[0], "dex density: forcedDensityArgs displayId");
        eq(320, args[1], "dex density: forcedDensityArgs dpi");
        eq(0, args[2], "dex density: forcedDensityArgs userId");
    }
    private static void check(boolean cond, String name) {
        checks++;
        if (!cond) {
            failures++;
            System.out.println("FAIL: " + name);
        }
    }

    private static void eq(Object expected, Object actual, String name) {
        checks++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            failures++;
            System.out.println("FAIL: " + name + " — expected <" + expected + ">, got <" + actual + ">");
        }
    }

    private static void eq(int expected, int actual, String name) {
        checks++;
        if (expected != actual) {
            failures++;
            System.out.println("FAIL: " + name + " — expected <" + expected + ">, got <" + actual + ">");
        }
    }

    private static void eq(boolean expected, boolean actual, String name) {
        checks++;
        if (expected != actual) {
            failures++;
            System.out.println("FAIL: " + name + " — expected <" + expected + ">, got <" + actual + ">");
        }
    }
}
