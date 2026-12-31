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
        longPress();
        touchLongClick();
        floatingDexLogic();
        dexDisplayDensity();
        dexAutoScale();
        touchFit();
        contentRect();
        touchMath();
        sps();
        annexBScanner();
        dexDisplayCache();
        dexSnap();
        navGeometry();
        dexStart();
        dexSpike();
        dexVoice();
        taskFields();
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

    // ---- LongPress (PRIV-299) ----
    // A hold past 500 ms fires once and only inside the touch slop; moving past
    // the slop cancels it before firing and turns a fired hold into a drag.
    // Touch.longClick holds LONG_CLICK_MS (550) so the view's 500 ms timer
    // fires while the synthesised finger is still down.
    private static void longPress() {
        eq(500L, LongPress.DEFAULT_TIMEOUT_MS, "longPress: Android timeout is 500 ms");

        LongPress lp = new LongPress();
        eq(LongPress.State.IDLE, lp.check(1000), "longPress: no press is idle");
        check(!lp.fired() && !lp.release(1000), "longPress: release with no press is not long");

        // Fires at the timeout, not before; firing is sticky.
        lp.press(1000, 100, 200, 10, LongPress.DEFAULT_TIMEOUT_MS);
        check(lp.pending() && !lp.fired(), "longPress: just pressed is pending");
        eq(LongPress.State.PENDING, lp.check(1499), "longPress: 499 ms is not a long-press");
        eq(LongPress.State.FIRED, lp.check(1500), "longPress: 500 ms fires");
        eq(LongPress.State.FIRED, lp.check(2000), "longPress: firing is sticky");
        check(lp.fired(), "longPress: fired()");
        check(lp.release(2100), "longPress: release after firing is long");
        check(!lp.pending() && !lp.fired(), "longPress: release resets");

        // A tap: release before the timeout.
        lp.press(0, 0, 0, 10, 500);
        check(!lp.release(100), "longPress: release at 100 ms is a tap");
        // Release at exactly the timeout fires (check inside release).
        lp.press(0, 0, 0, 10, 500);
        check(lp.release(500), "longPress: release at the timeout is long");

        // Movement inside the slop (3-4-5) keeps the hold; the slop edge does too.
        lp.press(1000, 100, 200, 10, 500);
        eq(LongPress.State.PENDING, lp.moved(1100, 103, 204), "longPress: move inside slop stays pending");
        eq(LongPress.State.FIRED, lp.moved(1600, 103, 204), "longPress: move inside slop at timeout fires");
        eq(LongPress.State.FIRED, lp.moved(1700, 110, 200), "longPress: move exactly to slop stays fired");

        // Movement past the slop before firing cancels; after firing it drags.
        lp.press(1000, 100, 200, 10, 500);
        eq(LongPress.State.CANCELLED, lp.moved(1100, 111, 200), "longPress: move past slop cancels");
        eq(LongPress.State.CANCELLED, lp.moved(2000, 100, 200), "longPress: cancelled stays cancelled");
        check(!lp.fired() && !lp.release(2100), "longPress: release after cancel is not long");
        lp.press(1000, 100, 200, 10, 500);
        eq(LongPress.State.FIRED, lp.check(1500), "longPress: fired before drag");
        eq(LongPress.State.DRAGGING, lp.moved(1600, 120, 200), "longPress: move after firing drags");
        eq(LongPress.State.DRAGGING, lp.moved(1700, 90, 200), "longpress: dragging stays dragging");
        check(lp.fired() && lp.release(1800), "longPress: release after a fired drag is long");

        // A new press forgets the old one; cancel() drops it outright.
        lp.press(1000, 0, 0, 10, 500);
        lp.press(2000, 50, 50, 10, 500);
        eq(LongPress.State.PENDING, lp.check(2499), "longPress: re-press resets the clock");
        lp.cancel();
        eq(LongPress.State.IDLE, lp.check(3000), "longPress: cancel drops the press");
        // Movement with no press is a no-op.
        eq(LongPress.State.IDLE, lp.moved(3000, 999, 999), "longPress: move with no press is idle");
    }

    private static void eq(float expected, float actual, String name) {
        checks++;
        if (Float.compare(expected, actual) != 0) {
            failures++;
            System.out.println("FAIL: " + name + " — expected <" + expected + ">, got <" + actual + ">");
        }
    }

    // ---- DexAutoScale / fresh-install default (PRIV-97) ----
    private static void dexAutoScale() {
        // Fresh install: no resolution key stored at all -> Auto; any stored key keeps the install.
        check(DexQualityDefaults.freshInstall(false, false, false, false, false), "fresh install: no keys");
        check(!DexQualityDefaults.freshInstall(true, false, false, false, false), "fresh install: profile stored");
        check(!DexQualityDefaults.freshInstall(false, true, false, false, false), "fresh install: auto flag stored");
        check(!DexQualityDefaults.freshInstall(false, false, true, false, false), "fresh install: custom flag stored");
        check(!DexQualityDefaults.freshInstall(false, false, false, true, false), "fresh install: width stored");
        check(!DexQualityDefaults.freshInstall(false, false, false, false, true), "fresh install: height stored");

        // normalize: clamp to 0.5-5.0, snap to 0.1 steps, default on NaN.
        eq(0.5, DexAutoScale.normalize(0.5), "normalize keeps 0.5");
        eq(1.0, DexAutoScale.normalize(1.0), "normalize keeps 1.0");
        eq(5.0, DexAutoScale.normalize(5.0), "normalize keeps 5.0");
        eq(0.5, DexAutoScale.normalize(0.1), "normalize clamps below min");
        eq(0.5, DexAutoScale.normalize(0.49), "normalize clamps 0.49");
        eq(5.0, DexAutoScale.normalize(9.9), "normalize clamps above max");
        eq(0.6, DexAutoScale.normalize(0.55), "normalize snaps 0.55 up");
        eq(0.5, DexAutoScale.normalize(0.54), "normalize snaps 0.54 down");
        eq(1.0, DexAutoScale.normalize(Double.NaN), "normalize NaN is default");
        eq(1.0, DexAutoScale.DEFAULT, "default scale is 1.0");

        // scaledSize: boundaries reproduce / scale the detected size exactly.
        eq(new int[]{1920, 1080}, DexAutoScale.scaledSize(1920, 1080, 1.0), "scale 1.0 is identity");
        eq(new int[]{960, 540}, DexAutoScale.scaledSize(1920, 1080, 0.5), "scale 0.5 halves");
        eq(new int[]{3840, 2160}, DexAutoScale.scaledSize(1920, 1080, 5.0), "scale 5.0 caps at 3840x2160");
        eq(new int[]{480, 270}, DexAutoScale.scaledSize(960, 540, 0.5), "scale 0.5 on smaller car");
        // Aspect preservation: each dimension within 1 px of the exact product, even for odd sizes.
        int[] odd = DexAutoScale.scaledSize(1001, 501, 1.3);
        check(Math.abs(odd[0] - 1001 * 1.3) <= 1 && Math.abs(odd[1] - 501 * 1.3) <= 1,
                "aspect preserved within 1 px for odd sizes");
        eq(new int[]{1001, 501}, DexAutoScale.scaledSize(1001, 501, 1.0), "scale 1.0 identity on odd sizes");
        // Out-of-range input is normalized first (clamped + snapped).
        eq(new int[]{1152, 648}, DexAutoScale.scaledSize(1920, 1080, 0.55), "scaledSize 0.55 snaps to 0.6");
        eq(new int[]{0, 0}, DexAutoScale.scaledSize(0, 0, 2.0), "scaledSize guards zero size");
        eq(new int[]{0, 0}, DexAutoScale.scaledSize(-1920, 1080, 2.0), "scaledSize guards negative width");
        eq(new int[]{0, 0}, DexAutoScale.scaledSize(1920, -1080, 2.0), "scaledSize guards negative height");
        eq(new int[]{3840, 2160}, DexAutoScale.scaledSize(1920, 1080, 3.0), "scale 3.0 caps at 3840x2160");

        // effectiveSize: non-Auto profiles ignore the scale entirely.
        eq(new int[]{1280, 800}, DexAutoScale.effectiveSize(false, 1920, 1080, 2.0, 1280, 800),
                "non-Auto keeps Performance size");
        eq(new int[]{1920, 1080}, DexAutoScale.effectiveSize(false, 1280, 720, 0.5, 1920, 1080),
                "non-Auto keeps Quality size");
        eq(new int[]{3840, 2160}, DexAutoScale.effectiveSize(true, 1920, 1080, 2.0, 1280, 800),
                "Auto scales the car size");
        eq("×1.0", DexAutoScale.label(1.0), "label formats default");
        eq("×2.5", DexAutoScale.label(2.54), "label normalizes before formatting");
    }

    // ---- TouchFit (PRIV-98) ----
    private static void touchFit() {
        int[] car = {1920, 1080};
        // Auto: the fallback is the scaled effective size, never the raw detected size.
        eq(new int[]{960, 540}, TouchFit.effectiveTouchSize(true, car, 0.5, 1280, 800),
                "touch fallback at 0.5 halves the car size");
        eq(new int[]{1920, 1080}, TouchFit.effectiveTouchSize(true, car, 1.0, 1280, 800),
                "touch fallback at 1.0 is the car size");
        eq(new int[]{3840, 2160}, TouchFit.effectiveTouchSize(true, car, 5.0, 1280, 800),
                "touch fallback at 5.0 caps at 3840x2160");
        check(!Arrays.equals(new int[]{1920, 1080},
                TouchFit.effectiveTouchSize(true, car, 0.5, 1280, 800)),
                "touch fallback at 0.5 is not the raw car size");
        // Fixed profiles: scale and car size are ignored.
        eq(new int[]{1280, 800}, TouchFit.effectiveTouchSize(false, car, 5.0, 1280, 800),
                "non-Auto keeps the fixed fallback");
        eq(new int[]{1920, 1080}, TouchFit.effectiveTouchSize(false, new int[]{1280, 720}, 0.5, 1920, 1080),
                "non-Auto keeps the fixed fallback at 0.5");
        // No usable car surface in Auto: fall back to the last effective size, not a raw guess.
        eq(new int[]{1280, 800}, TouchFit.effectiveTouchSize(true, null, 2.0, 1280, 800),
                "Auto without a car surface keeps the fallback");
        eq(new int[]{1280, 800}, TouchFit.effectiveTouchSize(true, new int[]{1080, 1920}, 2.0, 1280, 800),
                "Auto with a portrait surface keeps the fallback");
        eq(new int[]{1280, 800}, TouchFit.effectiveTouchSize(true, new int[]{0, 0}, 2.0, 1280, 800),
                "Auto with a zero surface keeps the fallback");
        check(TouchFit.isCarFitSize(1920, 1080) && !TouchFit.isCarFitSize(1080, 1920)
                && !TouchFit.isCarFitSize(479, 320) && !TouchFit.isCarFitSize(3841, 1080),
                "isCarFitSize: landscape within the Auto ranges only");
        // fitChanged (PRIV-114): an unchanged fit must not re-apply, or the drag
        // grip is cleared on every sync; any component changing counts.
        int[] fit = {1920, 1080, 1920, 1080, 1678, 853};
        check(!TouchFit.fitChanged(fit, fit.clone()), "fitChanged: identical fit is unchanged");
        check(TouchFit.fitChanged(fit, null), "fitChanged: nothing applied yet is changed");
        check(TouchFit.fitChanged(fit, new int[]{0, 0, 0, 0, 0, 0}), "fitChanged: first application is changed");
        for (int i = 0; i < 6; i++) {
            int[] other = fit.clone();
            other[i] += 1;
            check(TouchFit.fitChanged(fit, other), "fitChanged: component " + i + " changed");
        }

        // Remap on a resolution change: the same relative point lands on the same
        // relative DeX content under the new fit, not the old cached one. With the
        // stream made at the (scaled) touch size there is no letterbox, so the
        // relative position is preserved exactly up to the clamp.
        float[] before = TouchFit.affine(1920, 1080, 1920, 1080, 1920, 1080);
        float[] after = TouchFit.affine(960, 540, 960, 540, 960, 540); // car surface + DeX halved (0.5)
        float relX = 0.5f, relY = 0.25f;
        float bx = relX * 1920, by = relY * 1080;
        float ax = relX * 960, ay = relY * 540;
        check(Math.abs(Math.max(0f, Math.min(1919f, bx * before[0] + before[1])) / 1919f - relX) < 0.01
                && Math.abs(Math.max(0f, Math.min(1079f, by * before[2] + before[3])) / 1079f - relY) < 0.01,
                "touch fit before change preserves the relative point");
        check(Math.abs(Math.max(0f, Math.min(959f, ax * after[0] + after[1])) / 959f - relX) < 0.01
                && Math.abs(Math.max(0f, Math.min(539f, ay * after[2] + after[3])) / 539f - relY) < 0.01,
                "touch fit after a resolution change preserves the same relative point");
        // Letterboxed stream: the centre of the content still maps to the centre of
        // the touch display, so a centred tap stays centred after a remap.
        float[] boxed = TouchFit.affine(1920, 1080, 1280, 800, 1600, 900);
        check(Math.abs(Math.max(0f, Math.min(1599f, 960f * boxed[0] + boxed[1])) - 799.5f) < 2
                && Math.abs(Math.max(0f, Math.min(899f, 540f * boxed[2] + boxed[3])) - 449.5f) < 2,
                "letterboxed touch fit keeps the centre centred");
        // DexInputSize (PRIV-106): Desktop (1600x900) and the WFD pipe
        // (1920x1080) take their own real sizes; dexW/dexH (1280x800) is
        // neither. Unknown Desktop size -> {-1, -1}, not the Prefs value.
        int[] desktop = {1600, 900}, stream = {1920, 1080};
        eq(new int[]{1600, 900},
                DexInputSize.pick(2, 2, 60, desktop, stream, 1416, 720),
                "inputSize: Desktop target uses the real Desktop size");
        eq(new int[]{1920, 1080},
                DexInputSize.pick(60, 2, 60, desktop, stream, 1416, 720),
                "inputSize: WFD target uses the real stream size, not dexW/dexH");
        eq(new int[]{-1, -1},
                DexInputSize.pick(2, 2, 60, new int[]{-1, -1}, stream, 1416, 720),
                "inputSize: unknown Desktop size stays unknown");
        eq(new int[]{1416, 720},
                DexInputSize.pick(59, 2, 60, desktop, stream, 1416, 720),
                "inputSize: non-DeX target keeps the virtual display size");
        eq(new int[]{-1, -1},
                DexInputSize.pick(-1, 2, 60, desktop, stream, 1416, 720),
                "inputSize: no target is unknown");
    }


    // ---- DexDisplayCache (PRIV-114) ----
    private static void dexDisplayCache() {
        int[] live = {0, 2, 71}; // phone, recreated Desktop, WFD stream
        eq(2, DexDisplayCache.live(2, live), "live: current Desktop id kept");
        eq(-1, DexDisplayCache.live(9, live), "live: stale Desktop id (recreated as 2) dropped");
        eq(-1, DexDisplayCache.live(-1, live), "live: unset stays unset");
        eq(71, DexDisplayCache.live(71, live), "live: stream id kept");
        eq(-1, DexDisplayCache.live(82, live), "live: previous stream id dropped");
        eq(2, DexDisplayCache.onRemoved(2, 71), "onRemoved: other display removed, keep");
        eq(-1, DexDisplayCache.onRemoved(2, 2), "onRemoved: cached display removed, clear");
        eq(-1, DexDisplayCache.onRemoved(-1, 2), "onRemoved: unset stays unset");
        check(DexDisplayCache.due(1000, 0, 500), "due: never refreshed");
        check(!DexDisplayCache.due(1200, 1000, 500), "due: inside 500 ms throttle");
        check(DexDisplayCache.due(1500, 1000, 500), "due: throttle elapsed");
        // desktop (PRIV-117): first live Desktop wins in a scan; a stale
        // current or no cache takes the candidate, a listener (null list)
        // always takes the new display.
        eq(2, DexDisplayCache.desktop(2, 71, live), "desktop: current live wins over a second Desktop");
        eq(71, DexDisplayCache.desktop(9, 71, live), "desktop: stale current takes the candidate");
        eq(71, DexDisplayCache.desktop(-1, 71, live), "desktop: no cache takes the candidate");
        eq(71, DexDisplayCache.desktop(2, 71, null), "desktop: listener (no list) takes the new display");
        eq(71, DexDisplayCache.desktop(71, 71, live), "desktop: same display stays");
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
        // Stream carrying the Desktop at its real 1920x1080 (One UI 7 leaves the WFD
        // display at its default): stream == target, so the map is a pure stretch
        // with no letterbox offset — the old 1280x800 Prefs size invented one.
        float[] real = FitMap.affine(1774, 853, 1920, 1080, 1920, 1080);
        check(real[1] == 0f && real[3] == 0f, "real stream: no fit offset: ox=" + real[1] + " oy=" + real[3]);
        check(Math.abs(real[0] - 1920f / 1774f) < 1e-6f && Math.abs(real[2] - 1080f / 853f) < 1e-6f,
                "real stream: pure stretch factors: sx=" + real[0] + " sy=" + real[2]);
        check(Math.abs(FitMap.mapY(426, 1774, 853, 1920, 1080, 1920, 1080) - 539.1f) < 1,
                "real stream: mid-height tap maps by stretch only: "
                        + FitMap.mapY(426, 1774, 853, 1920, 1080, 1920, 1080));
        // The 1280x800 stream really letterboxes the 1920x1080 Desktop: 40 stream px
        // of bar top and bottom, i.e. a -60 target-px offset in y and none in x.
        float[] letter = FitMap.affine(1774, 853, 1280, 800, 1920, 1080);
        check(letter[1] == 0f && Math.abs(letter[3] + 60f) < 1e-4f,
                "letterbox stream: x offset 0, y offset -60: ox=" + letter[1] + " oy=" + letter[3]);
        check(Math.abs(FitMap.mapY(43, 1774, 853, 1280, 800, 1920, 1080)) < 1,
                "letterbox stream: just below the bar maps to ~0: "
                        + FitMap.mapY(43, 1774, 853, 1280, 800, 1920, 1080));
        check(Math.abs(FitMap.mapY(128, 1774, 853, 1280, 800, 1920, 1080) - 120f) < 1,
                "letterbox stream: tap below the bar undoes the 40px bar: "
                        + FitMap.mapY(128, 1774, 853, 1280, 800, 1920, 1080));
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
    // ---- ContentRect ----
    private static void contentRect() {
        // Full-width stable area (>= 80% of the surface) expands to the whole surface.
        eq(new int[]{0, 0, 1920, 1080},
                ContentRect.fullScreen(new int[]{12, 88, 1908, 992}, 1920, 1080, 160),
                "contentRect: full-width stable -> whole surface");
        // A card (< 80%) goes through cardScreen instead.
        eq(new int[]{0, 0, 1012, 800},
                ContentRect.fullScreen(new int[]{12, 10, 1000, 800}, 1920, 1080, 160),
                "contentRect: narrow stable -> card expansion");
        // Left gap within the margin: out to the edge, and as far past the other side.
        eq(new int[]{0, 0, 1012, 800},
                ContentRect.cardScreen(new int[]{12, 10, 1000, 800}, 1920, 1080, 160),
                "contentRect: card left margin + top band");
        // Right gap within the margin: out to the edge, and as far past the left side.
        eq(new int[]{88, 500, 1920, 1080},
                ContentRect.cardScreen(new int[]{100, 500, 1908, 1070}, 1920, 1080, 160),
                "contentRect: card right margin + bottom margin");
        // Every gap beyond the margin / band: unchanged.
        int[] wide = {100, 200, 1820, 900};
        eq(wide, ContentRect.cardScreen(wide, 1920, 1080, 160),
                "contentRect: card gaps beyond margin unchanged");
        // dpi 320 doubles the margin (64) and the band (256).
        eq(new int[]{0, 0, 1880, 900},
                ContentRect.cardScreen(new int[]{60, 200, 1820, 900}, 1920, 1080, 320),
                "contentRect: card margin/band scale with dpi");
        // navSkip: no stable area.
        eq(80, ContentRect.navSkip(true, null, new int[]{0, 0, 1920, 1080}, true, 160),
                "contentRect: navSkip no stable, right");
        eq(0, ContentRect.navSkip(true, null, new int[]{0, 0, 1920, 1080}, false, 160),
                "contentRect: navSkip no stable, left");
        eq(160, ContentRect.navSkip(true, null, new int[]{0, 0, 1920, 1080}, true, 320),
                "contentRect: navSkip no stable scales with dpi");
        // navSkip: a column on the bar's side.
        eq(100, ContentRect.navSkip(false, new int[]{100, 0, 1820, 1080},
                new int[]{0, 0, 1920, 1080}, false, 160), "contentRect: navSkip left column");
        eq(100, ContentRect.navSkip(false, new int[]{100, 0, 1820, 1080},
                new int[]{0, 0, 1920, 1080}, true, 160), "contentRect: navSkip right column");
        // navSkip: only the right bar starts below the top band.
        eq(88, ContentRect.navSkip(false, new int[]{0, 88, 1920, 1080},
                new int[]{0, 0, 1920, 1080}, true, 160), "contentRect: navSkip right band");
        eq(0, ContentRect.navSkip(false, new int[]{0, 88, 1920, 1080},
                new int[]{0, 0, 1920, 1080}, false, 160), "contentRect: navSkip left ignores band");
        eq(0, ContentRect.navSkip(false, new int[]{0, 0, 1920, 1080},
                new int[]{0, 0, 1920, 1080}, true, 160), "contentRect: navSkip no gap");
    }

    // ---- TouchMath ----
    private static void touchMath() {
        eq(0f, TouchMath.clamp(-5f, 100), "touchMath: clamp low");
        eq(99f, TouchMath.clamp(100f, 100), "touchMath: clamp high is last pixel");
        eq(50f, TouchMath.clamp(50f, 100), "touchMath: clamp keeps value");
        eq(10f, TouchMath.slopForDpi(160), "touchMath: slop at 160 dpi");
        eq(20f, TouchMath.slopForDpi(320), "touchMath: slop at 320 dpi");
        eq(0f, TouchMath.slopForDpi(0), "touchMath: slop at 0 dpi");
        eq(25f, TouchMath.map(10f, 2f, 5f, 100), "touchMath: map scales and offsets");
        eq(99f, TouchMath.map(200f, 1f, 0f, 100), "touchMath: map clamps high");
        eq(0f, TouchMath.map(-10f, 1f, 0f, 100), "touchMath: map clamps low");
        eq(1871f, TouchMath.pinchWidest(1, 0, 24, 64, 1920, 1080), "touchMath: pinch widest across");
        eq(951f, TouchMath.pinchWidest(0, 1, 24, 64, 1920, 1080), "touchMath: pinch widest down");
        eq(200f, TouchMath.pinchMinGap(1f, 24, 64, 1920, 1080), "touchMath: pinch min gap = 200 dp");
        eq(480f, TouchMath.pinchMaxGap(1f, 200f), "touchMath: pinch max gap = 480 dp");
        eq(1870f, TouchMath.pinchRoom(960, 540, 1, 0, 24, 64, 1920, 1080), "touchMath: pinch room at centre");
        eq(152f, TouchMath.pinchRoom(100, 100, 1, 0, 24, 64, 1920, 1080), "touchMath: pinch room near edge");
        eq(72f, TouchMath.pinchRoom(100, 100, 0, 1, 24, 64, 1920, 1080), "touchMath: pinch room vertical near top");
        eq(24f, TouchMath.pinchSlop(1f, 200f), "touchMath: pinch slop = 24 dp floor");
        eq(60f, TouchMath.pinchSlop(1f, 1000f), "touchMath: pinch slop = 6% of a wide gap");
        check(Math.abs(TouchMath.pinchStep(0.5) - Math.log(1.08)) < 1e-9, "touchMath: pinch step caps at one frame");
        check(Math.abs(TouchMath.pinchStep(0.01) - 0.01) < 1e-12, "touchMath: pinch step passes small zoom");
        check(Math.abs(TouchMath.pinchStep(-1.0) + Math.log(1.08)) < 1e-9, "touchMath: pinch step caps inward");
        eq(10f, TouchMath.fit(5f, 10f, 20f), "touchMath: fit floors");
        eq(20f, TouchMath.fit(25f, 10f, 20f), "touchMath: fit caps");
        eq(15f, TouchMath.fit(15f, 10f, 20f), "touchMath: fit keeps value");
        eq(15f, TouchMath.fit(5f, 20f, 10f), "touchMath: fit of an inverted range is its middle");
        eq(new int[]{1920, 1080, 160}, TouchMath.virtualSize(1920, 1080, 160, 0), "touchMath: virtual size native");
        eq(new int[]{1280, 720, 107}, TouchMath.virtualSize(1920, 1080, 160, 720), "touchMath: virtual size downscales with dpi");
        eq(new int[]{1920, 1080, 480}, TouchMath.virtualSize(1280, 720, 320, 1080), "touchMath: virtual size upscales with dpi");
        eq(1f, TouchMath.virtualScale(1080, 0), "touchMath: virtual scale native");
        eq(1f, TouchMath.virtualScale(0, 720), "touchMath: virtual scale no content");
        check(Math.abs(TouchMath.virtualScale(1080, 720) - 720f / 1080f) < 1e-6, "touchMath: virtual scale ratio");
        float[] step = TouchMath.slopStep(3f, 4f, 10f);
        check(step != null && step.length == 2 && step[0] == 6f && step[1] == 8f,
                "touchMath: slopStep normalises direction");
        check(TouchMath.slopStep(0f, 0f, 10f) == null, "touchMath: slopStep zero direction is null");
        float[] left = TouchMath.slopStep(-10f, 0f, 5f);
        check(left != null && left[0] == -5f && left[1] == 0f, "touchMath: slopStep keeps sign");
    }

    // ---- Sps ----
    private static void sps() {
        eq(null, Sps.spsSize(null), "sps: null");
        eq(null, Sps.spsSize(new byte[]{0x67}), "sps: too short");
        // Real DeX case: 1920x1080 coded as 1920x1088, bottom 8 px cropped
        // (crop step is 2 px per unit for a frame-mbs-only, chroma-1 stream).
        byte[] dex = buildSps(66, false, 1920, 1088, 0, 0, 0, 4, 0);
        eq(new int[]{1920, 1080}, Sps.spsSize(dex), "sps: displayable size undoes crop");
        eq(new int[]{1920, 1088, 0, 0, 1920, 1080}, Sps.spsGeometry(dex),
                "sps: geometry keeps coded size + crop rect");
        // No crop: displayable == coded.
        byte[] plain = buildSps(66, false, 1280, 720, 0, 0, 0, 0, 0);
        eq(new int[]{1280, 720}, Sps.spsSize(plain), "sps: uncropped size");
        eq(new int[]{1280, 720, 0, 0, 1280, 720}, Sps.spsGeometry(plain), "sps: uncropped geometry");
        // Cropped left/right: stepX is 2 px per unit for chroma 1.
        byte[] sideCrop = buildSps(66, false, 1280, 720, 1, 1, 0, 0, 0);
        eq(new int[]{1280, 720, 2, 0, 1278, 720}, Sps.spsGeometry(sideCrop),
                "sps: side crop steps by 2 px");
        // High profile: chroma/bit-depth/scaling-list block is skipped, not misread.
        eq(new int[]{1280, 720}, Sps.spsSize(buildSps(100, true, 1280, 720, 0, 0, 0, 0, 0)),
                "sps: high profile size");
        // VUI color aspects.
        eq(new int[]{Sps.RANGE_LIMITED, Sps.STANDARD_BT709, Sps.TRANSFER_SDR_VIDEO},
                Sps.spsColorAspects(buildSps(66, false, 1280, 720, 0, 0, 0, 0, 1)),
                "sps: VUI BT.709 limited");
        eq(new int[]{Sps.RANGE_FULL, Sps.STANDARD_BT601_PAL, Sps.TRANSFER_SDR_VIDEO},
                Sps.spsColorAspects(buildSps(66, false, 1280, 720, 0, 0, 0, 0, 2)),
                "sps: VUI BT.601 PAL full range");
        eq(new int[]{Sps.RANGE_LIMITED, -1, -1},
                Sps.spsColorAspects(buildSps(66, false, 1280, 720, 0, 0, 0, 0, 3)),
                "sps: VUI without colour description");
        eq(null, Sps.spsColorAspects(plain), "sps: no VUI -> no aspects");
        eq(null, Sps.spsColorAspects(dex), "sps: cropped SPS without VUI -> no aspects");
        // Emulation-prevention 0x03 drops only after two 0x00 before a byte <= 0x03.
        eq(new byte[]{0x67, 0, 0, 0x01, 0, 0, 0x02, 0, 0, 0x03, 0x05, 0x12},
                Sps.stripEmulationPrevention(new byte[]{0x67, 0, 0, 0x03, 0x01, 0, 0, 0x03, 0x02,
                        0, 0, 0x03, 0x05, 0x12}), "sps: strip emulation prevention");
        eq(new byte[]{1, 2, 3}, Sps.stripEmulationPrevention(new byte[]{1, 2, 3}),
                "sps: strip without pattern is identity");
    }

    // ---- AnnexBScanner ----
    private static void annexBScanner() {
        // A NAL is flushed only when the next NAL's header byte arrives.
        java.util.List<byte[]> got = new java.util.ArrayList<>();
        AnnexBScanner sc = new AnnexBScanner((nal, len) -> got.add(java.util.Arrays.copyOf(nal, len)));
        feed(sc, 0, 0, 1, 0x65, 0xAA, 0, 0, 1, 0x41, 0xBB);
        eq(1, got.size(), "annexB: first NAL flushed at second start code");
        eq(new byte[]{(byte) 0x65, (byte) 0xAA}, got.get(0), "annexB: first NAL bytes");
        feed(sc, 0, 0, 1, 0x41);
        eq(2, got.size(), "annexB: second NAL flushed at third start code");
        eq(new byte[]{(byte) 0x41, (byte) 0xBB}, got.get(1), "annexB: second NAL bytes");
        // Four-byte start codes work too.
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 0, 1, 0x65, 0xAA, 0, 0, 1, 0x41);
        eq(1, got.size(), "annexB: 4-byte start code");
        // A fragment marker (00 00 01 C0 XX XX) keeps the open NAL going.
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 1, 0x65, 0xAA, 0, 0, 1, 0xC0, 0x12, 0x34, 0xBB, 0, 0, 1, 0x41);
        eq(1, got.size(), "annexB: fragment marker flushes once");
        eq(new byte[]{(byte) 0x65, (byte) 0xAA, (byte) 0xBB}, got.get(0),
                "annexB: fragment marker skips 2 bytes, keeps NAL open");
        // A start code split across feeds still decides.
        got.clear();
        sc.reset();
        feed(sc, 0, 0);
        feed(sc, 1, 0x65, 0xAA);
        feed(sc, 0, 0, 1, 0x41);
        eq(1, got.size(), "annexB: start code split across feeds");
        // A single zero inside a NAL is data; zeros before a start code are not.
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 1, 0x65, 0, 0xAA, 0, 0, 0, 1, 0x41);
        eq(1, got.size(), "annexB: interior zero flushed");
        eq(new byte[]{(byte) 0x65, 0, (byte) 0xAA}, got.get(0), "annexB: interior zero kept");
        // A fragment marker straddling a feed boundary keeps skipCount.
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 1, 0x65, 0xAA, 0, 0, 1, 0xC0);
        feed(sc, 0x12, 0x34, 0xBB, 0, 0, 1, 0x41);
        eq(1, got.size(), "annexB: marker straddling feeds");
        eq(new byte[]{(byte) 0x65, (byte) 0xAA, (byte) 0xBB}, got.get(0),
                "annexB: straddled marker bytes skipped");
        // No start code yet: nothing is flushed. reset() drops the partial NAL.
        got.clear();
        sc.reset();
        feed(sc, 0x65, 0xAA);
        eq(0, got.size(), "annexB: no start code, no flush");
        sc.reset();
        feed(sc, 0, 0, 1, 0x41, 0xBB, 0, 0, 1, 0x42);
        eq(1, got.size(), "annexB: reset drops partial NAL");
        eq(new byte[]{(byte) 0x41, (byte) 0xBB}, got.get(0), "annexB: post-reset NAL only");

        // Zero runs of length 1, 2 and 3+ inside a NAL are data (only
        // >= 2 zeros followed by 1 is a start code); the 3-zero cap is the
        // byte loop's existing behaviour, kept by the bulk path.
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 1, 0x65, 0, 0xAA, 0, 0, 1, 0x41);
        eq(new byte[]{(byte) 0x65, 0, (byte) 0xAA}, got.get(0), "annexB: zero run of 1 inside NAL");
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 1, 0x65, 0, 0, 0xAA, 0, 0, 1, 0x41);
        eq(new byte[]{(byte) 0x65, 0, 0, (byte) 0xAA}, got.get(0), "annexB: zero run of 2 inside NAL");
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 1, 0x65, 0, 0, 0, 0xAA, 0, 0, 1, 0x41);
        eq(new byte[]{(byte) 0x65, 0, 0, 0, (byte) 0xAA}, got.get(0), "annexB: zero run of 3 inside NAL");
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 1, 0x65, 0, 0, 0, 0, 0xAA, 0, 0, 1, 0x41);
        eq(new byte[]{(byte) 0x65, 0, 0, 0, (byte) 0xAA}, got.get(0),
                "annexB: zero run of 4 capped at 3, like the byte loop");
        // A zero run straddling a feed boundary keeps its pending zero.
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 1, 0x65, 0);
        feed(sc, 0, 0xAA, 0, 0, 1, 0x41);
        eq(new byte[]{(byte) 0x65, 0, 0, (byte) 0xAA}, got.get(0), "annexB: zero run split across feeds");
        // A start code split as 00 | 00 01 across two feeds still decides.
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 1, 0x65, 0xAA, 0);
        feed(sc, 0, 1, 0x41);
        eq(1, got.size(), "annexB: start code split 00 | 00 01");
        eq(new byte[]{(byte) 0x65, (byte) 0xAA}, got.get(0), "annexB: split start code NAL bytes");
        // A fragment marker split as 00 00 | 01 C0 ... across two feeds.
        got.clear();
        sc.reset();
        feed(sc, 0, 0, 1, 0x65, 0xAA, 0, 0);
        feed(sc, 1, 0xC0, 0x12, 0x34, 0xBB, 0, 0, 1, 0x41);
        eq(new byte[]{(byte) 0x65, (byte) 0xAA, (byte) 0xBB}, got.get(0),
                "annexB: marker split 00 00 | 01 C0");
        // Long NAL through the bulk path: 10000 non-zero bytes grow the
        // 4096-byte buffer twice (across two feeds) before any flush.
        got.clear();
        sc.reset();
        byte[] longPayload = new byte[10000];
        for (int i = 0; i < longPayload.length; i++) longPayload[i] = (byte) (1 + (i % 254));
        feed(sc, 0, 0, 1, 0x65);
        sc.feed(longPayload, 0, 5000);
        sc.feed(longPayload, 5000, 5000);
        eq(0, got.size(), "annexB: long NAL not flushed before next header");
        feed(sc, 0, 0, 1, 0x41);
        eq(1, got.size(), "annexB: long NAL flushed at next header");
        eq(10001, got.get(0).length, "annexB: long NAL length through bulk growth");
        eq((byte) 0x65, got.get(0)[0], "annexB: long NAL header byte");
        for (int idx : new int[]{0, 4095, 4096, 8191, 8192, 9999}) {
            eq(longPayload[idx], got.get(0)[1 + idx], "annexB: long NAL payload byte " + idx);
        }
        // NAL boundaries identical to the byte loop: a mixed stream (bulk
        // runs, zero runs 1/2/3, fragment marker, 4-byte start code) fed
        // in awkward 1/2/4/3/5-byte chunks straddles every boundary.
        got.clear();
        sc.reset();
        byte[] stream = new byte[]{
                0, 0, 1, 0x65, (byte) 0xAA, (byte) 0xBB, 0, (byte) 0xCC, (byte) 0xDD,
                0, 0, (byte) 0xEE, 0, 0, 0, (byte) 0xFF,
                0, 0, 1, (byte) 0xC0, 0x12, 0x34, 0x11, 0x22,
                0, 0, 0, 1, 0x41, 0, (byte) 0x99,
                0, 0, 1, 0x42};
        int pos = 0;
        for (int chunk : new int[]{1, 2, 4, 3, 5}) {
            while (pos < stream.length) {
                int n = Math.min(chunk, stream.length - pos);
                sc.feed(stream, pos, n);
                pos += n;
            }
        }
        eq(2, got.size(), "annexB: mixed stream flushes only at next headers");
        eq(new byte[]{(byte) 0x65, (byte) 0xAA, (byte) 0xBB, 0, (byte) 0xCC, (byte) 0xDD,
                        0, 0, (byte) 0xEE, 0, 0, 0, (byte) 0xFF, 0x11, 0x22},
                got.get(0), "annexB: mixed stream first NAL (byte-loop identical)");
        eq(new byte[]{0x41, 0, (byte) 0x99}, got.get(1), "annexB: mixed stream second NAL");
        feed(sc, 0, 0, 1, 0x43);
        eq(new byte[]{0x42}, got.get(2), "annexB: mixed stream third NAL flushed last");
    }

    private static void feed(AnnexBScanner sc, int... bytes) {
        byte[] b = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) b[i] = (byte) bytes[i];
        sc.feed(b, 0, b.length);
    }

    /** Builds an H.264 SPS NAL (Annex B, one-byte header) for the given coded size. */
    private static byte[] buildSps(int profile, boolean high, int codedW, int codedH,
                                   int cropLeft, int cropRight, int cropTop, int cropBottom,
                                   int vuiMode) {
        BitWriter w = new BitWriter();
        w.u(0x67, 8); // NAL header: type 7 (SPS)
        w.u(profile, 8);
        w.u(0, 8); // constraint flags + reserved
        w.u(31, 8); // level_idc (arbitrary; not read back)
        w.ue(0); // seq_parameter_set_id
        if (high) {
            w.ue(1); // chroma_format_idc
            w.ue(0); // bit_depth_luma_minus8
            w.ue(0); // bit_depth_chroma_minus8
            w.u(0, 1); // transform_bypass_flag
            w.u(0, 1); // seq_scaling_list_present_flag
        }
        w.ue(0); // log2_max_frame_num_minus4
        w.ue(0); // pic_order_cnt_type
        w.ue(0); // log2_max_poc_lsb_minus4
        w.ue(0); // max_num_ref_frames
        w.u(0, 1); // gaps_in_frame_num_value_allowed_flag
        w.ue(codedW / 16 - 1); // pic_width_in_mbs_minus1
        w.ue(codedH / 16 - 1); // pic_height_in_map_units_minus1
        w.u(1, 1); // frame_mbs_only_flag
        w.u(0, 1); // direct_8x8_inference_flag
        boolean crop = cropLeft > 0 || cropRight > 0 || cropTop > 0 || cropBottom > 0;
        w.u(crop ? 1 : 0, 1); // frame_cropping_flag
        if (crop) {
            w.ue(cropLeft);
            w.ue(cropRight);
            w.ue(cropTop);
            w.ue(cropBottom);
        }
        if (vuiMode == 0) return w.bytes();
        w.u(1, 1); // vui_parameters_present_flag
        w.u(1, 1); // video_signal_type_present_flag
        w.u(5, 8); // video_format (unspecified)
        w.u(vuiMode == 2 ? 1 : 0, 1); // video_full_range_flag
        if (vuiMode == 3) {
            w.u(0, 1); // colour_description_present_flag
            return w.bytes();
        }
        w.u(1, 1); // colour_description_present_flag
        w.ue(vuiMode == 2 ? 9 : 1); // colour_primaries
        w.ue(vuiMode == 2 ? 8 : 1); // transfer_characteristics
        w.ue(vuiMode == 2 ? 9 : 1); // matrix_coefficients
        return w.bytes();
    }
    // ---- DexSnap (PRIV-293/294) ----
    private static void dexSnap() {
        // D1: slots always sum to W, leftWidth = round(W * f), vertical preserved.
        for (int w : new int[]{1920, 1280, 1919, 800, 1080}) {
            for (DexSnap.Ratio r : DexSnap.Ratio.values()) {
                check(DexSnap.leftWidth(w, r) + DexSnap.rightWidth(w, r) == w,
                        "snap: slots sum to W=" + w + " " + r.key());
            }
        }
        eq(1280, DexSnap.leftWidth(1920, DexSnap.Ratio.TWO_ONE), "snap: 2:1 left @1920");
        eq(640, DexSnap.rightWidth(1920, DexSnap.Ratio.TWO_ONE), "snap: 2:1 right @1920");
        eq(640, DexSnap.leftWidth(1920, DexSnap.Ratio.ONE_TWO), "snap: 1:2 left @1920");
        eq(1280, DexSnap.rightWidth(1920, DexSnap.Ratio.ONE_TWO), "snap: 1:2 right @1920");
        eq(960, DexSnap.leftWidth(1920, DexSnap.Ratio.ONE_ONE), "snap: 1:1 left @1920");
        eq(960, DexSnap.leftWidth(1919, DexSnap.Ratio.ONE_ONE), "snap: 1:1 left @1919 (odd)");
        eq(959, DexSnap.rightWidth(1919, DexSnap.Ratio.ONE_ONE), "snap: 1:1 right @1919 (odd)");
        eq(0, DexSnap.leftWidth(0, DexSnap.Ratio.ONE_ONE), "snap: no width -> 0");
        eq(new int[]{0, 52, 1280, 858},
                DexSnap.slotBounds(1920, DexSnap.Ratio.TWO_ONE, DexSnap.Side.LEFT, 52, 858, false, 100, 500),
                "snap: left slot keeps top/bottom");
        eq(new int[]{1280, 52, 1920, 858},
                DexSnap.slotBounds(1920, DexSnap.Ratio.TWO_ONE, DexSnap.Side.RIGHT, 52, 858, false, 100, 500),
                "snap: right slot is the complement");
        eq(new int[]{640, 52, 1920, 858},
                DexSnap.slotBounds(1920, DexSnap.Ratio.ONE_TWO, DexSnap.Side.RIGHT, 52, 858, false, 100, 500),
                "snap: 1:2 right slot keeps top/bottom");
        eq(new int[]{0, 52, 500, 858},
                DexSnap.slotBounds(1920, DexSnap.Ratio.TWO_ONE, DexSnap.Side.LEFT, 52, 858, true, 300, 500),
                "snap: move-only keeps width, moves to edge");
        eq(new int[]{1420, 52, 1920, 858},
                DexSnap.slotBounds(1920, DexSnap.Ratio.ONE_ONE, DexSnap.Side.RIGHT, 52, 858, true, 300, 500),
                "snap: move-only right keeps width");
        eq(new int[]{300, 52, 800, 858},
                DexSnap.slotBounds(1920, DexSnap.Ratio.ONE_ONE, DexSnap.Side.NONE, 52, 858, false, 300, 500),
                "snap: NONE leaves bounds alone");
        // D2: threshold and hysteresis.
        eq(120, DexSnap.threshold(1920, 240), "snap: T @1920/240 = 120");
        eq(50, DexSnap.threshold(800, 160), "snap: T @800/160 = max(48dp, round(800/16))");
        eq(48, DexSnap.threshold(100, 160), "snap: T floor is 48dp");
        eq(144, DexSnap.releaseThreshold(120, 240), "snap: release = T + 16dp");
        eq(DexSnap.Side.LEFT, DexSnap.decide(120, 900, 1920, 120), "snap: left edge at T arms");
        eq(DexSnap.Side.NONE, DexSnap.decide(121, 900, 1920, 120), "snap: left past T does not arm");
        eq(DexSnap.Side.RIGHT, DexSnap.decide(500, 1800, 1920, 120), "snap: right edge at T arms");
        eq(DexSnap.Side.NONE, DexSnap.decide(500, 1799, 1920, 120), "snap: right past T does not arm");
        DexSnap.ArmTracker tr = new DexSnap.ArmTracker();
        eq(DexSnap.Side.LEFT, tr.update(50, 800, 1920, 240), "snap: tracker arms left");
        eq(DexSnap.Side.LEFT, tr.update(144, 800, 1920, 240), "snap: tracker holds inside release band");
        eq(DexSnap.Side.NONE, tr.update(145, 800, 1920, 240), "snap: tracker releases past band");
        eq(DexSnap.Side.RIGHT, tr.update(500, 1900, 1920, 240), "snap: tracker arms right");
        tr.reset();
        eq(DexSnap.Side.RIGHT, tr.update(500, 1900, 1920, 240), "snap: after reset, re-arms from scratch");
        // D3: state matrix.
        check(!DexSnap.shouldSnap(false, false, true, DexSnap.Side.LEFT), "snap: disabled never snaps");
        check(!DexSnap.shouldSnap(true, true, true, DexSnap.Side.LEFT), "snap: fullscreen never snaps");
        check(!DexSnap.shouldSnap(true, false, false, DexSnap.Side.LEFT), "snap: before slop never snaps");
        check(DexSnap.shouldSnap(true, false, true, DexSnap.Side.LEFT), "snap: enabled+armed snaps");
        check(!DexSnap.shouldSnap(true, false, true, DexSnap.Side.NONE), "snap: unarmed stays free");
        check(DexSnap.isFullscreen(0, 0, 1920, 1080, 1920, 1080), "snap: full rect is fullscreen");
        check(!DexSnap.isFullscreen(0, 52, 1920, 1080, 1920, 1080), "snap: caption offset is not fullscreen");
        // Clamp: at least 48dp of the window stays on the display.
        eq(new int[]{-1128, 52, 72, 858},
                DexSnap.clampWindow(-1500, 52, -300, 858, 1920, 1080, 240),
                "snap: clamp keeps 48dp strip (72px @240) on the left");
        eq(new int[]{1848, 52, 2448, 858},
                DexSnap.clampWindow(2000, 52, 2600, 858, 1920, 1080, 240),
                "snap: clamp keeps 48dp strip on the right");
        eq(new int[]{100, 52, 700, 858},
                DexSnap.clampWindow(100, 52, 700, 858, 1920, 1080, 240),
                "snap: clamp keeps an on-display window");
        eq(DexSnap.Ratio.ONE_ONE, DexSnap.Ratio.fromKey(null), "snap: null ratio is 1:1");
        eq(DexSnap.Ratio.ONE_ONE, DexSnap.Ratio.fromKey("bogus"), "snap: unknown ratio is 1:1");
        eq(DexSnap.Ratio.TWO_ONE, DexSnap.Ratio.fromKey("2:1"), "snap: fromKey 2:1");
        eq("2/3", DexSnap.Ratio.TWO_ONE.slotLabel(DexSnap.Side.LEFT), "snap: label left 2:1");
        eq("1/3", DexSnap.Ratio.TWO_ONE.slotLabel(DexSnap.Side.RIGHT), "snap: label right 2:1");
        eq("1/2", DexSnap.Ratio.ONE_ONE.slotLabel(DexSnap.Side.RIGHT), "snap: label 1:1");
        check(DexSnap.easeOut(0) == 0 && DexSnap.easeOut(150) == 1 && DexSnap.easeOut(999) == 1,
                "snap: easeOut endpoints");
        check(Math.abs(DexSnap.easeOut(75) - 0.75) < 1e-9, "snap: easeOut mid is 0.75");
        eq(DexSnap.Ratio.SIXTEEN_NINE, DexSnap.Ratio.fromKey("16:9"), "snap: fromKey 16:9");
        eq(DexSnap.Ratio.FULL, DexSnap.Ratio.fromKey("full"), "snap: fromKey full");
        eq(new int[]{0, 0, 1920, 1080}, DexSnap.sixteenNineBounds(1920, 1080, DexSnap.Side.LEFT), "snap: 16:9 fills a 16:9 display");
        eq(new int[]{0, 60, 1920, 1140}, DexSnap.sixteenNineBounds(1920, 1200, DexSnap.Side.LEFT), "snap: 16:9 on taller display is centred");
        eq(new int[]{0, 0, 1920, 1080}, DexSnap.fullscreenBounds(1920, 1080), "snap: full bounds");
        eq(new int[]{0, 0, 1920, 1080}, DexSnap.slotFor(1920, 1080, DexSnap.Ratio.FULL, DexSnap.Side.RIGHT, 10, 900, false, 0, 100), "snap: slotFor full ignores side");
        eq(new int[]{0, 60, 1920, 1140}, DexSnap.slotFor(1920, 1200, DexSnap.Ratio.SIXTEEN_NINE, DexSnap.Side.LEFT, 10, 900, false, 0, 100), "snap: slotFor 16:9 left is centred");
    }

    // ---- NavGeometry ----
    private static void navGeometry() {
        eq(92, NavGeometry.widthPx(1280, 160), "nav: 92dp @160dpi on wide surface");
        eq(92, NavGeometry.widthPx(1280, 160), "nav: width is dpi-scaled target, not 72dp");
        eq(53, NavGeometry.widthPx(320, 160), "nav: narrow surface keeps screenW/6 cap (320/6), no 40px floor");
        eq(53, NavGeometry.widthPx(319, 160), "nav: 319px surface also capped, not floored to 40");
        eq(0, NavGeometry.widthPx(0, 160), "nav: no width -> 0");
        check(NavGeometry.slotHeight(720, 0, 160, 5) >= 56, "nav: slot >= 56dp on tall bar");
        eq(36, (int) NavGeometry.slotHeight(200, 0, 160, 5), "nav: short bar: computed slot (36.8), no 56dp floor");
        eq(56, (int) NavGeometry.slotHeight(296, 0, 160, 5), "nav: boundary: 5x56dp + 2x8dp padding fits exactly -> floor");
        eq(55, (int) NavGeometry.slotHeight(295, 0, 160, 5), "nav: boundary-1px: 5x56dp + padding no longer fits -> computed");
        check(5 * NavGeometry.slotHeight(200, 0, 160, 5) + 2 * 8 <= 200, "nav: 5 slots + padding never exceed barH");
        check(!NavGeometry.inCloseZone(750, 1000, 1000), "nav: taskbar x=3/4 exactly -> not Close");
        check(NavGeometry.inCloseZone(751, 1000, 1000), "nav: taskbar x just past 3/4 -> Close");
        eq(-1, NavGeometry.buttonAt(0, 720, 0, 160, 5, -1), "nav: y above bar -> -1");
        eq(0, NavGeometry.buttonAt(0, 720, 0, 160, 5, 20), "nav: first slot is button 0");
        eq(4, NavGeometry.buttonAt(0, 720, 0, 160, 5, 710), "nav: last slot is button 4");
        eq(-1, NavGeometry.buttonAt(0, 720, 0, 160, 5, 800), "nav: y below bar -> -1");
        check(Math.abs(NavGeometry.centreY(0, 720, 0, 160, 5, 0) - (8 + 0.5f * NavGeometry.slotHeight(720, 0, 160, 5))) < 0.01f, "nav: centreY matches slot formula");
    }

    private static void dexStart() {
        check(DexStart.deferForSurface(true, false), "dexstart: Auto + no surface -> defer");
        check(!DexStart.deferForSurface(true, true), "dexstart: Auto + valid surface -> start now (pendingStart cleared)");
        check(!DexStart.deferForSurface(false, false), "dexstart: manual start never defers");
        check(!DexStart.timedOut(0, 999_999, 60_000), "dexstart: startedAt 0 -> never timed out");
        check(!DexStart.timedOut(1_000, 61_000, 60_000), "dexstart: exactly 60s -> not yet timed out");
        check(DexStart.timedOut(1_000, 61_001, 60_000), "dexstart: >60s -> timed out (checked before pendingStart wait)");
    }

    // ---- TaskFields (PRIV-296) ----
    // TaskInfo declares taskId/displayId/bounds; the binder returns the
    // RunningTaskInfo subclass, so getDeclaredField on it threw NoSuchField.

    // ---- DexVoice (PRIV-298) ----
    private static void dexVoice() {
        eq(true, DexVoice.isWake("Hej Jarvis"), "voice wake");
        eq(true, DexVoice.isWake("hej, dżarwis"), "voice wake alt");
        eq(false, DexVoice.isWake("hej tomku"), "voice no wake");
        eq(DexVoice.LAUNCH, DexVoice.parseUtterance("Otwórz Firefox")[0], "voice launch");
        eq("firefox", DexVoice.argOf("Otwórz Firefox", DexVoice.parseUtterance("Otwórz Firefox")), "voice arg");
        eq(DexVoice.CLOSE_ALL, DexVoice.parseUtterance("Zamknij wszystko")[0], "voice close_all");
        eq(true, DexVoice.isDestructive(DexVoice.CLOSE_ALL), "voice destructive");
        eq(false, DexVoice.isDestructive(DexVoice.LAUNCH), "voice safe");
        eq(DexVoice.TYPE, DexVoice.parseUtterance("Napisz zażółć")[0], "voice type");
        eq(DexVoice.MOVE_LEFT, DexVoice.parseUtterance("Przesuń okno w lewo")[0], "voice move");
        eq(DexVoice.CONFIRM, DexVoice.parseUtterance("Tak")[0], "voice confirm");
        eq("otwórz", DexVoice.jsonString("{\"action\":\"otwórz\",\"arg\":\"x\"}", "action"), "voice json");
        eq(null, DexVoice.jsonString("{\"a\":1}", "action"), "voice json absent");
        eq("a\"b", DexVoice.jsonString("{\"action\":\"a\\\"b\"}", "action"), "voice json escape");
        eq("a\\\"b", DexVoice.jsonEscape("a\"b"), "voice escape");
        byte[] h = DexVoice.wavHeader(new byte[10], 16000);
        eq(44, h.length, "voice wav len");
        eq("RIFF", new String(h, 0, 4, java.nio.charset.StandardCharsets.US_ASCII), "voice wav magic");
        int riffSize = (h[4] & 255) | ((h[5] & 255) << 8) | ((h[6] & 255) << 16) | ((h[7] & 255) << 24);
        eq(46, riffSize, "voice wav riff size");
        int dataSize = (h[40] & 255) | ((h[41] & 255) << 8);
        eq(10, dataSize, "voice wav data size");
        String uniJson = "{\"reply\":\"za" + "\\" + "u017c" + "\\" + "u00f3" + "\\" + "u0142" + "\\" + "u0107\"}";
        eq("zażółć", DexVoice.jsonString(uniJson, "reply"), "voice unicode");
        eq("a/b", DexVoice.jsonString("{\"reply\":\"a\\/b\"}", "reply"), "voice slash");
        eq(DexVoice.CLOSE, DexVoice.parseUtterance("Zamknij Firefox")[0], "voice close");
        eq("firefox", DexVoice.argOf("Zamknij Firefox", DexVoice.parseUtterance("Zamknij Firefox")), "voice close arg");
        eq(DexVoice.RESIZE_BIG, DexVoice.parseUtterance("Powiększ okno")[0], "voice resize big");
        eq(DexVoice.BACK, DexVoice.parseUtterance("Wróć")[0], "voice back");
        eq(DexVoice.CANCEL, DexVoice.parseUtterance("Nie")[0], "voice cancel");
        eq(true, DexVoice.isWake("Hej Jarvis!"), "voice punctuation");
        eq("a\\nb", DexVoice.jsonEscape("a\nb"), "voice newline escape");
        eq(String.valueOf(DexVoice.TYPE), DexVoice.resolve(null, null, "Napisz hi")[0], "voice resolve fallback");
        eq("hi", DexVoice.resolve(null, null, "Napisz hi")[1], "voice resolve arg");
        eq(String.valueOf(DexVoice.LAUNCH), DexVoice.resolve("launch", "firefox", "Napisz hi")[0], "voice resolve hermes");
        eq(String.valueOf(DexVoice.UNKNOWN), DexVoice.resolve("???", null, "blablabla")[0], "voice resolve unknown");
        eq(true, DexVoice.validUrl("http://192.168.10.100:8080"), "voice url ip");
        eq(true, DexVoice.validUrl(" https://hermes.local:8443/path "), "voice url https");
        eq(false, DexVoice.validUrl(""), "voice url empty");
        eq(false, DexVoice.validUrl(null), "voice url null");
        eq(false, DexVoice.validUrl("192.168.10.100:8080"), "voice url no scheme");
        eq(false, DexVoice.validUrl("ftp://hermes"), "voice url ftp");
        eq(false, DexVoice.validUrl("http://"), "voice url no host");
        eq(false, DexVoice.validUrl("http://a b"), "voice url space");
        eq(false, DexVoice.validUrl("http://:8080"), "voice url port only");
        eq("192.168.10.100:8080", DexVoice.hostOf("http://192.168.10.100:8080/stt"), "voice host");
        eq(null, DexVoice.hostOf("nope"), "voice host bad");
    }

    private static void dexSpike() {
        int[] b = DexSpike.parseBounds("789, 0 - 1741, 1024");
        eq(789, b[0], "spike bounds left"); eq(0, b[1], "spike bounds top");
        eq(1741, b[2], "spike bounds right"); eq(1024, b[3], "spike bounds bottom");
        int[] dash = DexSpike.parseBounds("789,0-1741,1024");
        eq(1741, dash[2], "spike dash bounds no spaces");
        int[] neg = DexSpike.parseBounds("-10, -20 - 1741, 1024");
        eq(-10, neg[0], "spike negative left"); eq(-20, neg[1], "spike negative top");
        eq(null, DexSpike.parseBounds("nope"), "spike bad bounds");
        eq(null, DexSpike.parseBounds(null), "spike null bounds");
        String dump = "  * Task{23691ed #8925 type=standard A=10378:io.github.forkmaintainers.iceraven U=0 mode=freeform\n"
                + "    mBounds=Rect(789, 0 - 1741, 1024)\n"
                + "  * Task{abc #1 A=1000:com.other U=0 mode=fullscreen\n    mBounds=Rect(0, 0 - 1920, 1080)";
        int[] found = DexSpike.freeformBounds(dump, "io.github.forkmaintainers.iceraven");
        check(found != null, "spike freeform bounds found");
        if (found != null) eq(789, found[0], "spike freeform bounds");
        eq(null, DexSpike.freeformBounds(dump, "com.other"), "spike fullscreen task skipped");
        eq(null, DexSpike.freeformBounds(dump, "io.github.forkmaintainers.iceraven2"), "spike pkg boundary");
        eq(null, DexSpike.freeformBounds(null, "x"), "spike null dump");
        eq(null, DexSpike.freeformBounds(dump, null), "spike null pkg");
        eq(8925, DexSpike.parseTaskId("Task{23691ed #8925 type=standard"), "spike task id");
        eq(-1, DexSpike.parseTaskId("no id"), "spike no task id");
        eq(1265, DexSpike.captionPoint(b)[0], "spike caption x centre");
        eq(5, DexSpike.captionPoint(b)[1], "spike caption y top+5");
        eq(null, DexSpike.captionPoint(null), "spike caption null");
        eq(5, DexSpike.captionPoint(new int[]{0, 0, 100, 20})[1], "spike caption small height top+5");
        eq(1735, DexSpike.cornerPoint(b)[0], "spike corner x inset");
        eq(1018, DexSpike.cornerPoint(b)[1], "spike corner y inset");
        eq(null, DexSpike.cornerPoint(null), "spike corner null");
        eq("cmd activity task resize 8925 400 100 1400 900",
                DexSpike.resizeCmd(8925, new int[]{400, 100, 1400, 900}), "spike resize cmd");
        eq(null, DexSpike.resizeCmd(-1, b), "spike resize bad task");
        eq(null, DexSpike.resizeCmd(1, null), "spike resize null bounds");
        eq("input -d 2 swipe 1265 40 965 40 400", DexSpike.swipeCmd(2, 1265, 40, 965, 40, 400), "spike swipe cmd");
        eq("input -d 2 tap 960 540", DexSpike.tapCmd(2, 960, 540), "spike tap cmd");
        check(DexSpike.isAsciiOnly("spik 123"), "spike ascii ok");
        check(!DexSpike.isAsciiOnly("zażółć"), "spike polish not ascii");
        check(!DexSpike.isAsciiOnly(null), "spike ascii null");
        check(DexSpike.isAsciiOnly(""), "spike ascii empty");
        check(!DexSpike.isAsciiOnly("\t"), "spike ascii tab");
        eq("spik%%%s123", DexSpike.escapeInputText("spik% 123"), "spike text escape");
        eq(null, DexSpike.escapeInputText("zażółć"), "spike polish text null");
        eq("input -d 2 text 'spik%s123'", DexSpike.textCmd(2, "spik 123"), "spike text cmd quoted");
        eq(null, DexSpike.textCmd(2, null), "spike text null");
        eq(null, DexSpike.textCmd(2, ""), "spike text empty");
        check(!DexSpike.moved(b, b), "spike no move");
        check(DexSpike.moved(b, new int[]{589, 0, 1541, 1024}), "spike moved 200px");
        check(DexSpike.moved(b, new int[]{789, 100, 1741, 1124}), "spike moved Y only");
        check(!DexSpike.moved(null, b), "spike moved null");
        check(!DexSpike.moved(b, new int[]{1, 2}), "spike moved short");
        check(!DexSpike.resized(b, new int[]{589, 0, 1541, 1024}), "spike same size not resized");
        check(DexSpike.resized(b, new int[]{789, 0, 1541, 1024}), "spike resized narrower");
        check(DexSpike.resized(b, new int[]{789, 0, 1741, 900}), "spike resized height only");
        check(!DexSpike.resized(null, b), "spike resized null");
    }

    private static void taskFields() {
        TaskInfoLike base = new TaskInfoLike(11, 2, "bounds");
        RunningTaskInfoLike sub = new RunningTaskInfoLike(42, 2, "sub-bounds");
        eq(42, TaskFields.intValue(sub, "taskId", -1), "taskFields: taskId from superclass");
        eq(2, TaskFields.intValue(sub, "displayId", -1), "taskFields: displayId from superclass");
        eq("sub-bounds", TaskFields.value(sub, "bounds"), "taskFields: bounds from superclass");
        eq(11, TaskFields.intValue(base, "taskId", -1), "taskFields: base taskId");
        eq(-1, TaskFields.intValue(sub, "missing", -1), "taskFields: missing int is default");
        eq(null, TaskFields.value(sub, "missing"), "taskFields: missing value is null");
        eq(null, TaskFields.value(null, "bounds"), "taskFields: null object value is null");
        eq(7, TaskFields.intValue(null, "taskId", 7), "taskFields: null object int is default");
        check(TaskFields.hasField(sub, "bounds"), "taskFields: hasField finds superclass field");
        check(!TaskFields.hasField(sub, "missing"), "taskFields: hasField missing");
        check(!TaskFields.hasField(new NoBounds(), "bounds"), "taskFields: hasField false without bounds");
        // firstOnDisplay: skips other displays, keeps order, null when none match.
        NoBounds phone = new NoBounds();
        phone.displayId = 0;
        check(TaskFields.firstOnDisplay(java.util.List.of(phone, sub), 2) == sub,
                "taskFields: firstOnDisplay skips phone task");
        check(TaskFields.firstOnDisplay(java.util.List.of(phone), 2) == null,
                "taskFields: firstOnDisplay none on display is null");
        check(TaskFields.firstOnDisplay(java.util.List.of(sub, base), 2) == sub,
                "taskFields: firstOnDisplay keeps list order");
        check(TaskFields.firstOnDisplay(null, 2) == null, "taskFields: firstOnDisplay null list");
    }

    /** Stand-in for android.app.TaskInfo: the hidden fields live here. */
    private static class TaskInfoLike {
        int taskId;
        int displayId;
        Object bounds;

        TaskInfoLike(int taskId, int displayId, Object bounds) {
            this.taskId = taskId;
            this.displayId = displayId;
            this.bounds = bounds;
        }
    }

    /** Stand-in for ActivityManager.RunningTaskInfo: declares no TaskInfo fields. */
    private static final class RunningTaskInfoLike extends TaskInfoLike {
        String description;

        RunningTaskInfoLike(int taskId, int displayId, Object bounds) {
            super(taskId, displayId, bounds);
        }
    }

    /** A task type with no bounds field at all (the first getTasks overload's shape). */
    private static final class NoBounds {
        int displayId;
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

    // ---- Touch.longClick (PRIV-299 review) ----
    // DOWN first, UP only after LONG_CLICK_MS (>500 ms); a second longClick
    // inside the hold lifts the first finger and ends with its own UP, not
    // a stuck finger; a scroll inside the slop keeps holding, past it drags.
    private static void touchLongClick() {
        android.os.Handler h = new android.os.Handler();
        java.util.List<Integer> actions = new java.util.ArrayList<>();
        java.util.List<float[]> points = new java.util.ArrayList<>();
        Touch t = new Touch(h, e -> {
            actions.add(e.getAction());
            points.add(new float[]{e.getX(), e.getY()});
        });
        t.area(1920, 1080, 160, null, 1920, 1080);
        int down = android.view.MotionEvent.ACTION_DOWN;
        int up = android.view.MotionEvent.ACTION_UP;
        int move = android.view.MotionEvent.ACTION_MOVE;

        // One longClick: DOWN now, still down at 549 ms, UP at 550 ms.
        t.longClick(100, 200);
        eq(java.util.List.of(down), actions, "touch longClick: DOWN first");
        h.advanceBy(549);
        eq(java.util.List.of(down), actions, "touch longClick: still down at 549 ms");
        h.advanceBy(1);
        eq(java.util.List.of(down, up), actions, "touch longClick: UP at 550 ms");
        eq(100f, points.get(0)[0], "touch longClick: DOWN x");
        eq(200f, points.get(0)[1], "touch longClick: DOWN y");
        eq(100f, points.get(1)[0], "touch longClick: UP at the press x");
        eq(200f, points.get(1)[1], "touch longClick: UP at the press y");

        // Two longClicks 300 ms apart: the second lifts the first, then its
        // own UP lands — without holdLift removal the first lift would cancel
        // the second hold and the finger would stay down.
        actions.clear();
        points.clear();
        t.longClick(300, 300);
        h.advanceBy(300);
        t.longClick(300, 300);
        eq(java.util.List.of(down, up, down), actions, "touch longClick: second press lifts the first");
        h.advanceBy(549);
        eq(java.util.List.of(down, up, down), actions, "touch longClick: second hold still down at 549 ms");
        h.advanceBy(1);
        eq(java.util.List.of(down, up, down, up), actions, "touch longClick: second hold lifts");

        // Scroll while holding: inside the slop (10 px at 160 dpi) no drag,
        // past it a drag from the press point, lifted after DRAG_END_MS.
        actions.clear();
        points.clear();
        t.longClick(500, 500);
        h.advanceBy(100);
        t.scroll(-5, 0);
        eq(java.util.List.of(down), actions, "touch longClick: scroll inside slop keeps holding");
        t.scroll(-20, 0);
        eq(java.util.List.of(down, up, down, move, move), actions,
                "touch longClick: scroll past slop lifts and drags from the press point");
        eq(500f, points.get(2)[0], "touch longClick: drag DOWN at the press x");
        eq(500f, points.get(2)[1], "touch longClick: drag DOWN at the press y");
        h.advanceBy(Touch.DRAG_END_MS);
        eq(java.util.List.of(down, up, down, move, move, up), actions,
                "touch longClick: drag lifts after DRAG_END_MS");
    }

    private static void eq(long expected, long actual, String name) {
        checks++;
        if (expected != actual) {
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

    private static void eq(int[] expected, int[] actual, String name) {
        checks++;
        if (!Arrays.equals(expected, actual)) {
            failures++;
            System.out.println("FAIL: " + name + " — expected " + Arrays.toString(expected)
                    + ", got " + Arrays.toString(actual));
        }
    }

    private static void eq(byte[] expected, byte[] actual, String name) {
        checks++;
        if (!Arrays.equals(expected, actual)) {
            failures++;
            System.out.println("FAIL: " + name + " — expected " + Arrays.toString(expected)
                    + ", got " + Arrays.toString(actual));
        }
    }

    /** MSB-first bit writer for building SPS NALs in tests (u / Exp-Golomb ue). */
    private static final class BitWriter {
        private final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        private int cur;
        private int nbits;

        void u(int value, int count) {
            for (int i = count - 1; i >= 0; i--) {
                cur = (cur << 1) | ((value >> i) & 1);
                if (++nbits == 8) {
                    out.write(cur);
                    cur = 0;
                    nbits = 0;
                }
            }
        }

        void ue(int codeNum) {
            int code = codeNum + 1;
            int zeros = 31 - Integer.numberOfLeadingZeros(code);
            for (int i = 0; i < zeros; i++) u(0, 1);
            u(code, zeros + 1);
        }

        byte[] bytes() {
            if (nbits > 0) out.write(cur << (8 - nbits));
            return out.toByteArray();
        }
    }
}
