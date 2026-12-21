package pl.qbanin.anyautodex;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Decodes the DeX display's video and feeds it to the compositor's input surface, the way the
 * virtual display does in normal mode.
 * <p>
 * The source is the phone's own Wi-Fi Display client: in the activator's loopback it believes a
 * wireless DeX sink is connected, so it encodes the DeX display (H.264) and streams it over
 * RTP/UDP to the loopback port the activator advertised ({@code Dex}). This class owns that
 * socket, pulls the NAL units out of the RTP payloads and hands them to a {@link MediaCodec}
 * (run synchronously, so no callback classes are needed), whose output is the compositor's
 * input {@link Surface}.
 * <p>
 * The WFD wire format (as Samsung actually sends it): a 12-byte RTP header, then the payload as
 * N x 188-byte chunks. Each chunk is a 4-byte header ({@code 0x47} plus three metadata bytes)
 * followed by 184 bytes of the H.264 Annex-B stream, which continues across chunks; the tail of
 * a chunk is padded with {@code 0x93}. The parameter sets come before the first frame, so the
 * codec (AVC, or HEVC if the phone sent it) is chosen from them.
 */
public final class DexStream {
    private static final String TAG = "AnyAuto";
    // NALs wait here between the packet and the codec's input buffer; limited by bytes, not by
    // count (one IDR can be hundreds of KB, and the queue must not grow unbounded while the
    // codec output is full)
    private static final int MAX_NAL_BYTES = 32 * 1024 * 1024;

    private final DatagramSocket sock;
    private final Surface out;
    private final int width, height;

    private Thread thread;
    private final ArrayDeque<byte[]> nals = new ArrayDeque<>();
    private int nalBytes; // the queue is limited by bytes, not by count
    // TEMP debug: periodic status + packet count
    private long rxPackets;
    private long lastStatusMs;
    // TEMP debug (v0.25, Manager item 2): trailing 0x93 bytes seen at the tail of video-chunk
    // bodies. Each 188-byte chunk is [4-byte header][184 bytes Annex-B]; the tail is padded with
    // 0x93 when the Annex-B stream does not fill the chunk. Counting them reveals whether the
    // "artifact band at the bottom" is caused by 0x93 padding being fed into the Annex-B stream.
    private long tail0x93Count;
    private long videoChunkCount;
    private volatile MediaCodec codec;
    private volatile boolean running;
    // the last parameter sets seen: a stream that starts mid-way, or a codec retry, needs them
    private byte[] vps, sps, pps;
    private boolean hevc;
    private final CodecState listener;
    // the in-flight FU-A
    private byte[] fu;
    private int fuLen;
    // Samsung chunked stream: the Annex-B scanner state (a NAL can span datagrams)
    // TS chunk size / video PID live in RtpPacket (pure, tested).
    private int abZeros; // trailing zero bytes held back until the next byte decides (0-3)
    private byte[] abNal = new byte[4096];
    private int abNalLen;
    // Fragment-marker scanner state: after a 00 00 01 start code the NEXT byte decides
    // whether it is a fragment marker (C0 XX XX — bytes after it continue the open NAL)
    // or a real NAL start (flush the pending NAL). abSkipCount holds the bytes still to
    // skip after a marker (survives across datagrams when a marker straddles a boundary).
    private boolean abAfterStartCode;
    private int abSkipCount;
    private int framesPresented; // TEMP debug: first frames into the surface
    // MediaCodec (C2) paces its output on the input presentation times. Feeding every buffer
    // time 0 makes it process the first batch, then stall waiting for later times that never
    // come (the DeX preview froze after 3 frames, the NAL queue growing). Advance it per NAL.
    private long inputTsUs;
        private static final long FRAME_TIME_US = 40000; // 1/25 s: the DeX stream's frame time (25 fps)
    // The watchdog (Manager Step 3): a decoder that accepts the format but stays silent — no
    // frame presented for WATCHDOG_MS — is released and ladderIndex moves past it, so a stalled
    // hardware decoder falls through to the software one (and vice versa).
    private long lastFrameMs;
    private int ladderIndex;
    private static final long WATCHDOG_MS = 6000;
    // A proven (sticky) decoder can still get stuck — it stops consuming input even though
    // NALs keep arriving (presented freezes while the queue grows to the cap). Restart it after
    // PROVEN_WATCHDOG_MS of silence to clear its state, so it does not stay stuck forever.
    private static final long PROVEN_WATCHDOG_MS = 10000;
    // v0.21 sticky decoder (Manager #3): once a decoder has presented PROVEN_THRESHOLD
    // frames, it is "proven" and the watchdog keeps it even when a static desktop goes
    // silent (no new NALs) — instead of cycling past it into a death loop that exhausts
    // the ladder into a terminal codec=false.
    private int framesWithCodec;
    private boolean codecProven;
    private static final int PROVEN_THRESHOLD = 60;
    // Preview-only stats (not shown on the car): presented frames in the last 1 s window,
    // published as fps() once a full window elapses. lastFrameMs doubles as the latency clock.
    private volatile long fps;
    private long fpsWindowStartMs;
    private int fpsWindowFrames;

    /** Codec state changes; off the stream thread. */
    interface CodecState {
        void codec(boolean ok, String detail);
    }

    /**
     * @param sock  a socket already bound to the loopback port the activator will advertise;
     *              its packets are the DeX display's video
     * @param out   where the decoded frames go (the compositor's input surface)
     */
    public DexStream(DatagramSocket sock, Surface out, int width, int height, CodecState listener) {
        this.sock = sock;
        this.out = out;
        this.width = width;
        this.height = height;
        this.listener = listener;
    }

    /** Presented frames per second over the last 1 s window (0 until a window elapses). */
    public long fps() {
        return fps;
    }

    /** Milliseconds since the last presented frame, or -1 if none yet. */
    public long lastFrameAgoMs() {
        return lastFrameMs == 0 ? -1 : System.currentTimeMillis() - lastFrameMs;
    }

    public long presentedFrames() {
        return framesPresented;
    }

    /** Runs until {@link #release()} (the socket close ends the loop). */
    public void start() {
        running = true;
        abZeros = 0;
        abNalLen = 0;
        abAfterStartCode = false;
        abSkipCount = 0;
        fps = 0;
        fpsWindowStartMs = 0;
        fpsWindowFrames = 0;
        thread = new Thread(this::loop, "AnyDex-video");
        thread.setDaemon(true);
        thread.start();
        Log.d(TAG, "dex stream: receiving video on port " + sock.getLocalPort());
    }

    /** Stops the decoder and closes the socket; safe to call more than once. */
    public void release() {
        stopKeepingSocket().close();
    }

    /** Stops the decoder without closing the socket and returns it: the DeX session keeps
     *  streaming to it while the car's screen is away, and re-opening the card takes it back. */
    public DatagramSocket stopKeepingSocket() {
        running = false;
        // v0.25 diagnostics (Manager item 3): log why the stream stopped, with the session state
        // at that moment. A silent session death (the state leaves ACTIVE while the WFD source
        // keeps streaming into the drain) was previously invisible — the "AnyDex-video" loop
        // exited without a log.
        Log.i(TAG, "dex stream: stopped (state=" + DexSession.get().state() + ")");
        Thread t = thread;
        thread = null;
        if (t != null) {
            try {
                t.join(1000); // let it finish the iteration and drop a codec it created under us
            } catch (InterruptedException ignored) {
            }
        }
        MediaCodec c = codec;
        codec = null;
        if (c != null) {
            try {
                c.stop();
            } catch (IllegalStateException ignored) {
            }
            try {
                c.release();
            } catch (IllegalStateException ignored) {
            }
        }
        return sock;
    }

    // ------------------------------------------------------------------ the one thread

    private void loop() {
        try {
            sock.setSoTimeout(50); // wake for the codec pump even between packets
        } catch (SocketException e) {
            Log.w(TAG, "dex stream: " + e);
            return;
        }
        byte[] buf = new byte[65536];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running) {
            boolean packet = true;
            try {
                sock.receive(p);
            } catch (SocketException closed) {
                break;
            } catch (InterruptedIOException timeout) {
                packet = false; // no packet yet: just pump the codec
            } catch (IOException other) {
                Log.w(TAG, "dex stream: " + other);
                break;
            }
            if (packet) rxPackets++;
            if (packet) DexSession.get().dumpDatagram(p.getData(), p.getOffset(), p.getLength()); // TEMP debug
            try {
                if (packet) parse(p.getData(), p.getOffset(), p.getLength());
                feed();
                pump(info);
            } catch (Exception e) {
                Log.e(TAG, "dex stream: loop error", e);
            }
            long nowMs = System.currentTimeMillis();
            if (nowMs - lastStatusMs >= 30000) { // TEMP debug: periodic status
                lastStatusMs = nowMs;
                Log.i(TAG, "dex status: rx=" + rxPackets + " queue=" + nals.size() + " nalBytes=" + nalBytes + " presented=" + framesPresented + " codec=" + (codec != null) + " tail0x93=" + tail0x93Count + " videoChunks=" + videoChunkCount);
            }
            // Watchdog: a configured decoder that presents no frame for WATCHDOG_MS (or
            // PROVEN_WATCHDOG_MS if it is proven/sticky) is released and re-created. A
            // non-proven decoder moves to the next in the ladder; a proven decoder is restarted
            // in place (it is the one that works). On restart, the pre-IDR NALs are discarded
            // so the new decoder starts from the nearest IDR.
            MediaCodec silent = codec;
            long watchdogMs = codecProven ? PROVEN_WATCHDOG_MS : WATCHDOG_MS;
            if (silent != null && nowMs - lastFrameMs >= watchdogMs) {
                boolean wasProven = codecProven;
                try { silent.stop(); } catch (IllegalStateException ignored) {}
                try { silent.release(); } catch (IllegalStateException ignored) {}
                codec = null;
                codecProven = false;
                framesWithCodec = 0;
                if (!wasProven) ladderIndex++; // move past the silent decoder (non-proven only)
                discardPreIdr(); // start the new decoder from the nearest IDR
                Log.w(TAG, "dex stream: decoder silent for " + (nowMs - lastFrameMs) + " ms"
                        + (wasProven ? " (proven, restarting in place)" : ", trying the next"));
                chooseCodec();
            }
        }
    }


    /** Present the finished frames into the surface (non-blocking). */
    private void pump(MediaCodec.BufferInfo info) {
        MediaCodec c = codec;
        if (c == null) return;
        for (;;) {
            int o;
            try {
                o = c.dequeueOutputBuffer(info, 0);
            } catch (IllegalStateException e) {
                return; // released under us
            }
            if (o < 0) return;
            c.releaseOutputBuffer(o, true); // present it into the surface
            if (framesPresented < 3) Log.i(TAG, "dex stream: presented frame " + framesPresented); // TEMP debug
            framesPresented++;
            lastFrameMs = System.currentTimeMillis(); // the watchdog's silence clock resets
            // Preview-only FPS: count this frame in the 1 s window, publish on rollover.
            if (fpsWindowStartMs == 0) {
                fpsWindowStartMs = lastFrameMs;
                fpsWindowFrames = 1; // count the first frame too, or fps reads one low
            } else if (lastFrameMs - fpsWindowStartMs >= 1000) {
                fps = (fpsWindowFrames + 1) * 1000L / (lastFrameMs - fpsWindowStartMs);
                fpsWindowStartMs = lastFrameMs;
                fpsWindowFrames = 0;
            } else {
                fpsWindowFrames++;
            }
            framesWithCodec++;
            if (framesWithCodec >= PROVEN_THRESHOLD && !codecProven) {
                codecProven = true;
                Log.i(TAG, "dex stream: decoder proven (" + framesWithCodec + " frames), sticky");
            }
        }
    }

    private void feed() {
        MediaCodec c = codec;
        if (c == null) return;
        // Peek-first: only dequeue an input buffer when there is a NAL to feed it. A dequeued
        // buffer stays in the client's hands until queueInputBuffer returns it, so the old
        // "dequeue, then discover the queue is empty and return" path lost one buffer from the
        // pool every time the queue was empty (feed() runs per datagram + tick, the queue is
        // often empty) — after a few dozen seconds the pool was exhausted, dequeueInputBuffer
        // returned -1 forever, and the codec only presented frames from its internal backlog
        // (the ~10 s burst / ~10 s silence rhythm). Every dequeued buffer now goes back
        // through queueInputBuffer.
        for (;;) {
            byte[] nal = nals.peekFirst();
            if (nal == null) return; // nothing to feed — do not touch the buffers
            int i;
            try {
                i = c.dequeueInputBuffer(0);
            } catch (IllegalStateException e) {
                return;
            }
            if (i < 0) return; // no free buffers
            ByteBuffer b = c.getInputBuffer(i);
            if (b == null || b.capacity() < nal.length + 4) {
                c.queueInputBuffer(i, 0, 0, inputTsUs, 0); // return the buffer (empty)
                return;
            }
            nals.pollFirst();
            nalBytes -= nal.length;
            b.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 1);
            b.put(nal, 0, nal.length);
            // Advance the PTS per queued NAL: E0 markers (type 0) are rejected in emit() before
            // queueing, so every queued NAL produces a presented frame (25 fps = 40 ms).
            inputTsUs += FRAME_TIME_US;
            c.queueInputBuffer(i, 0, nal.length + 4, inputTsUs, 0);
        }
    }

    /**
     * Discard the non-IDR NALs before the first IDR in the queue, so the restarted decoder
     * starts from a keyframe. The parameter sets (SPS, PPS) are kept (the decoder needs them
     * to decode the IDR). For HEVC the whole queue is cleared (a simpler fallback).
     */
    private void discardPreIdr() {
        ArrayDeque<byte[]> q = nals;
        if (q.isEmpty()) return;
        if (hevc) {
            int n = q.size();
            int b = nalBytes;
            q.clear();
            nalBytes = 0;
            if (n > 0) Log.i(TAG, "dex stream: cleared " + n + " NALs (" + b + " bytes)");
            return;
        }
        // H.264: keep the parameter sets (SPS=7, PPS=8) and from the first IDR (5) onwards;
        // discard the non-IDR slices before the first IDR
        List<byte[]> keep = new ArrayList<>();
        int keepBytes = 0;
        int discarded = 0;
        int discardedBytes = 0;
        boolean afterIdr = false;
        for (byte[] nal : q) {
            int type = nal[0] & 0x1F;
            if (!afterIdr && type != 5 && type != 7 && type != 8) {
                discarded++;
                discardedBytes += nal.length;
            } else {
                if (type == 5) afterIdr = true;
                keep.add(nal);
                keepBytes += nal.length;
            }
        }
        q.clear();
        q.addAll(keep);
        nalBytes = keepBytes;
        if (discarded > 0) {
            Log.i(TAG, "dex stream: discarded " + discarded + " pre-IDR NALs ("
                    + discardedBytes + " bytes), kept " + keep.size() + " NALs");
        }
    }

    /** One RTP datagram: header, then the payload's NAL unit(s). */
    private void parse(byte[] d, int off, int len) {
        int at = RtpPacket.payloadOffset(d, off, len);
        if (at < 0) return;
        int n = RtpPacket.payloadLength(d, off, len);
        if (n <= 0) return;
        // Samsung's source does not use RFC 6184 (FU-A / STAP-A): the payload is N x 188-byte
        // chunks whose 184 data bytes continue the Annex-B stream across chunks.
        if (RtpPacket.isTsPayload(d, at, n)) {
            parseTsChunks(d, at, n);
            return;
        }
        int type = d[at] & 0x1F;
        if (type == 28) { // FU-A: one NAL, split
            int h = d[at + 1];
            if ((h & 0x80) != 0) { // start
                fu = new byte[Math.max(16, n)];
                fu[0] = (byte) ((d[at] & 0xE0) | (h & 0x1F));
                fuLen = 1 + (n - 2);
                System.arraycopy(d, at + 2, fu, 1, n - 2);
            } else if ((h & 0x40) != 0 && fu != null) { // end
                growFu(n - 2);
                System.arraycopy(d, at + 2, fu, fuLen, n - 2);
                fuLen += n - 2;
                emit(fu, fuLen);
                fu = null;
            } else if (fu != null) { // middle
                growFu(n - 2);
                System.arraycopy(d, at + 2, fu, fuLen, n - 2);
                fuLen += n - 2;
            }
        } else if (type == 24) { // STAP-A: several NALs, 2-byte length prefixed
            int i = at + 1;
            while (i + 2 <= at + n) {
                int l = ((d[i] & 0xFF) << 8) | (d[i + 1] & 0xFF);
                if (l <= 0 || i + 2 + l > at + n) break;
                emitRange(d, i + 2, l);
                i += 2 + l;
            }
        } else { // a single, complete NAL
            emitRange(d, at, n);
        }
    }

    /**
     * The payload as N x 188-byte TS packets. Only the video PID's body is fed to the
     * Annex-B scanner; other PIDs (e.g., 0x1100 "C0" units) are metadata and are discarded.
     * <p>
     * The payload offset depends on the adaptation-field control (AFC, byte 3 bits 7-6):
     * AFC=1 carries data in [4..188); AFC=3 has an adaptation field of
     * {@code 1 + adaptation_field_length} bytes first (length byte at [4], then the field,
     * mostly 0xFF stuffing) and the payload follows it; AFC=2/0 carry no payload. Feeding
     * the adaptation field as data injected ~40-95 stuffing bytes into the middle of a
     * slice NAL: ffmpeg counts 918 decode errors on the raw body vs 1 with the field
     * skipped, and the decoder concealed most of the damage — the rest showed up as
     * transient pink macroblock rectangles, worst in the last slice rows (the taskbar).
     */
    private void parseTsChunks(byte[] d, int at, int n) {
        for (int c = 0; c + RtpPacket.TS_CHUNK <= n; c += RtpPacket.TS_CHUNK) {
            int payloadOff = RtpPacket.tsPayloadOffset(d, at + c);
            if (payloadOff < 0) continue; // no payload: bad sync, AFC=2/0, or adaptation eats it
            if (RtpPacket.tsPid(d, at + c) != RtpPacket.VIDEO_PID) continue; // C0 metadata units
            // TEMP debug (v0.25, Manager item 2): count the trailing 0x93 bytes of the
            // payload. The chunk tail is padded with 0x93 when the Annex-B stream does
            // not fill it; counting them reveals how much a "trim trailing 0x93" would
            // cut (and whether a real data byte that happens to be 0x93 would be cut
            // off, corrupting the frame tail).
            int bodyEnd = at + c + RtpPacket.TS_CHUNK;
            int e = bodyEnd;
            while (e > at + c + payloadOff && (d[e - 1] & 0xFF) == 0x93) e--;
            tail0x93Count += (bodyEnd - e);
            videoChunkCount++;
            feedAnnexB(d, at + c + payloadOff, RtpPacket.TS_CHUNK - payloadOff);
        }
    }

    /** Stream bytes into the start-code scanner; finished NALs go to {@link #emit}. */
    private void feedAnnexB(byte[] d, int off, int len) {
        for (int i = 0; i < len; i++) {
            int b = d[off + i] & 0xFF;
            if (abSkipCount > 0) { // skipping the bytes of a fragment marker
                abSkipCount--;
                continue;
            }
            if (b == 0) {
                abAfterStartCode = false; // a zero cannot follow a start code
                if (abZeros < 3) abZeros++;
                continue;
            }
            if (abAfterStartCode) { // the byte after a 00 00 01 start code
                abAfterStartCode = false;
                if (b == 0xC0) {
                    // A fragment marker (00 00 01 C0 XX XX): the bytes after it
                    // continue the NAL that was open before it — skip C0 and the
                    // 2-byte counter, and keep that NAL open (no flush).
                    abSkipCount = 2;
                } else {
                    // A real NAL start: the pending NAL is complete
                    flushNal();
                    appendNalByte(b);
                }
                continue;
            }
            if (abZeros >= 2 && b == 1) { // a start code: the next byte decides
                abAfterStartCode = true;
                abZeros = 0;
                continue;
            }
            for (int z = 0; z < abZeros; z++) appendNalByte(0);
            abZeros = 0;
            appendNalByte(b);
        }
    }

    private void appendNalByte(int b) {
        if (abNalLen == abNal.length) {
            byte[] nb = new byte[abNal.length * 2];
            System.arraycopy(abNal, 0, nb, 0, abNalLen);
            abNal = nb;
        }
        abNal[abNalLen++] = (byte) b;
    }

    private void flushNal() {
        if (abNalLen > 0) {
            emit(abNal, abNalLen);
            abNalLen = 0;
        }
    }

    private void growFu(int more) {
        if (fuLen + more <= fu.length) return;
        byte[] b = new byte[Math.max(fu.length * 2, fuLen + more)];
        System.arraycopy(fu, 0, b, 0, fuLen);
        fu = b;
    }

    private void emitRange(byte[] d, int off, int len) {
        byte[] nal = new byte[len];
        System.arraycopy(d, off, nal, 0, len);
        emit(nal, len);
    }

    /** A complete NAL unit; the first parameter set picks the codec. */
    /** A complete NAL unit. Parameter sets are cached; the codec is created — or retried after a
     *  failure — on the next SPS (with its VPS, for HEVC); the phone re-sends them before keyframes,
     *  so a stream that started mid-way recovers. */
    private void emit(byte[] nal, int len) {
        if (len == 0) return;
        int type = nal[0] & 0x1F;
        if (type == 0) return; // Samsung's 12-byte marker NAL, not video
        byte[] n = Arrays.copyOf(nal, len);
        if (type == 32) {
            vps = n;
            hevc = true;
        } else if (type == 7 || type == 33) {
            sps = n;
            if (type == 33) hevc = true;
        } else if (type == 8 || type == 34) {
            pps = n;
            if (type == 34) hevc = true;
        }
        boolean param = type == 7 || type == 8 || type == 32 || type == 33 || type == 34;
        if (codec == null && param && sps != null && (!hevc || vps != null)) chooseCodec();
        nals.addLast(n);
        nalBytes += n.length;
        while (nalBytes > MAX_NAL_BYTES && !nals.isEmpty()) nalBytes -= nals.removeFirst().length;
    }

    /** Creates (or re-tries) the codec from the parameter sets seen so far. */
    private void chooseCodec() {
        String mime = hevc ? "video/hevc" : "video/avc";
        try {
            MediaFormat fmt = new MediaFormat();
            fmt.setString(MediaFormat.KEY_MIME, mime);
            if (hevc) {
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(vps));
                fmt.setByteBuffer("csd-1", ByteBuffer.wrap(sps));
                if (pps != null) fmt.setByteBuffer("csd-2", ByteBuffer.wrap(pps));
            } else {
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(sps));
                if (pps != null) fmt.setByteBuffer("csd-1", ByteBuffer.wrap(pps));
            }
            // The stream's coded size, read from its SPS — the true dimensions (the DeX
            // stream is 1920x1080), not the prefs hint, which can disagree with the
            // bitstream. The C2 layer demands KEY_WIDTH/KEY_HEIGHT in the configure()
            // format and will not derive them from the SPS in csd-0 (the S23 / Android 15
            // logs "width is missing, which is required for image/video components").
            int[] geo = hevc ? null : spsGeometry(sps);
            int w = geo != null ? geo[0] : width;
            int h = geo != null ? geo[1] : height;
            fmt.setInteger(MediaFormat.KEY_WIDTH, w);
            fmt.setInteger(MediaFormat.KEY_HEIGHT, h);
            // The coded frame is macroblock-aligned (1920x1080 is coded as 1920x1088), so
            // the decoder's buffer carries padding rows/columns outside the displayable
            // area. KEY_CROP tells it where the real picture is; without it the compositor
            // shows the whole coded buffer and the padding shows up as edge artifacts.
            if (geo != null && (geo[2] != 0 || geo[3] != 0 || geo[4] != w || geo[5] != h)) {
                fmt.setInteger(MediaFormat.KEY_CROP_LEFT, geo[2]);
                fmt.setInteger(MediaFormat.KEY_CROP_TOP, geo[3]);
                fmt.setInteger(MediaFormat.KEY_CROP_RIGHT, geo[4]); // exclusive
                fmt.setInteger(MediaFormat.KEY_CROP_BOTTOM, geo[5]); // exclusive
                Log.i(TAG, "dex stream: SPS crop " + geo[2] + "," + geo[3] + " - "
                        + geo[4] + "," + geo[5] + " in coded " + w + "x" + h);
            }
            // Qualcomm's QC2 on Android 15 validates the format's color aspects and
            // rejects an all-unspecified one: native_configure throws IllegalArgumentException
            // with "expected specified color aspects (0:0:0:0)" logged just before. The DeX
            // stream is SDR: BT.709 standard, limited (MPEG) range.
            // Trust the SPS VUI when it describes the stream; fall back to limited-range
            // BT.709 SDR (the DeX stream is SDR). Symbolic constants only: the numeric
            // values are not the ones used elsewhere (1 is COLOR_RANGE_FULL and
            // COLOR_TRANSFER_LINEAR in android.media.MediaFormat), and the old hardcoded
            // 1/1/1 told the decoder full-range linear — lifted blacks, lowered whites,
            // washed-out low-contrast picture.
            int[] aspects = hevc ? null : spsColorAspects(sps);
            int range = aspects != null && aspects[0] >= 0 ? aspects[0] : MediaFormat.COLOR_RANGE_LIMITED;
            int standard = aspects != null && aspects[1] >= 0 ? aspects[1] : MediaFormat.COLOR_STANDARD_BT709;
            int transfer = aspects != null && aspects[2] >= 0 ? aspects[2] : MediaFormat.COLOR_TRANSFER_SDR_VIDEO;
            Log.i(TAG, "dex stream: color aspects range=" + range + " standard=" + standard
                    + " transfer=" + transfer + (aspects != null ? " (from SPS VUI)" : " (default limited/BT.709/SDR)"));
            fmt.setInteger(MediaFormat.KEY_COLOR_RANGE, range);
            fmt.setInteger(MediaFormat.KEY_COLOR_STANDARD, standard);
            fmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER, transfer);

            MediaCodec c = tryDecodeLadder(mime, fmt);
            if (c == null) throw new IOException("no decoder accepted the format");
            c.start();
            if (!running) {
                c.release(); // released under us: don't publish it
                return;
            }
            codec = c;
            lastFrameMs = System.currentTimeMillis(); // the watchdog's silence clock starts here
            Log.i(TAG, "dex stream: decoding " + mime + " " + w + "x" + h);
            framesWithCodec = 0;
            codecProven = false; // a fresh decoder is not yet proven
            if (listener != null) listener.codec(true, null);
        } catch (Exception e) {
            Log.e(TAG, "dex stream: cannot decode: " + e, e);
            if (listener != null) listener.codec(false, String.valueOf(e));
        }
    }

    /**
     * The device's decoders for this mime, the preferred (usually the hardware) one first.
     * Returns the first that accepts the format — configured but not yet started — or null.
     * A decoder that rejects is released. Without the ladder a single rejection in
     * native_configure (as on the S23 with the colorless format) fails the whole stream.
     */
    private MediaCodec tryDecodeLadder(String mime, MediaFormat fmt) {
        List<String> order = new ArrayList<>();
        MediaCodecList mcl = new MediaCodecList(MediaCodecList.ALL_CODECS);
        String preferred = mcl.findDecoderForFormat(fmt);
        if (preferred != null) order.add(preferred);
        for (MediaCodecInfo ci : mcl.getCodecInfos()) {
            if (ci.isEncoder()) continue;
            for (String t : ci.getSupportedTypes()) {
                if (t.equalsIgnoreCase(mime) && !order.contains(ci.getName())) {
                    order.add(ci.getName());
                    break;
                }
            }
        }

        // The preferred (usually the hardware) decoder first, then the rest. The watchdog
        // (loop) moves ladderIndex past a decoder that stays silent, so a stalled hardware
        // decoder falls through to the software one.
        // v0.21 wraparound (Manager #2): try all decoders starting at ladderIndex and,
        // after the last index, wrap back to the first — so the ladder never exhausts into
        // a terminal codec=false when the watchdog has moved past every decoder.
        int size = order.size();
        int start = size > 0 ? ladderIndex % size : 0;
        for (int attempt = 0; attempt < size; attempt++) {
            int i = (start + attempt) % size;
            String name = order.get(i);
            MediaCodec c = null;
            try {
                c = MediaCodec.createByCodecName(name);
                c.configure(fmt, out, null, 0);
                Log.i(TAG, "dex stream: decoder " + name);
                ladderIndex = i; // the watchdog moves past this one if it stays silent
                return c;
            } catch (Exception e) {
                if (c != null) {
                    try { c.release(); } catch (Exception ignored) {}
                }
                Log.w(TAG, "dex stream: decoder " + name + " rejected: " + e);
            }
        }
        return null;
    }
    /**
     * The coded frame geometry of an H.264 SPS NAL unit (Annex B: one-byte NAL header, then the
     * RBSP payload). Returns {@code {codedWidth, codedHeight, cropLeft, cropTop, cropRight,
     * cropBottom}} in pixels, where the crop rect {@code (cropLeft, cropTop) - (cropRight,
     * cropBottom)} is the displayable area inside the coded frame (exclusive right/bottom), or
     * null when the SPS cannot be parsed.
     * <p>
     * Field order per ITU-T H.264 7.3.2.2 (the same one FFmpeg's h264_ps.c reads). It exists
     * because the C2 layer — e.g. Qualcomm's on the S23, Android 15 — demands KEY_WIDTH and
     * KEY_HEIGHT in the configure() format and does not derive them from the SPS in csd-0.
     * The coded size is a whole number of macroblocks, so a 1920x1080 stream is coded as
     * 1920x1088 with the bottom 8 pixels cropped away; giving the decoder only the cropped
     * size and no KEY_CROP leaves those padding rows in the picture at the edges.
     */
    /** A parsed SPS: its displayable size, the coded frame size plus crop rect, and the
     *  bit reader positioned at the VUI flag. */
    private static final class SpsParse {
        final int width, height; // displayable (cropped) size
        final int codedWidth, codedHeight, cropLeft, cropTop, cropRight, cropBottom;
        final Bits bits;
        SpsParse(int width, int height, int codedWidth, int codedHeight,
                 int cropLeft, int cropTop, int cropRight, int cropBottom, Bits bits) {
            this.width = width;
            this.height = height;
            this.codedWidth = codedWidth;
            this.codedHeight = codedHeight;
            this.cropLeft = cropLeft;
            this.cropTop = cropTop;
            this.cropRight = cropRight;
            this.cropBottom = cropBottom;
            this.bits = bits;
        }
    }

    private static SpsParse parseSps(byte[] spsNal) {
        if (spsNal == null || spsNal.length < 5) return null;
        Bits b = new Bits(stripEmulationPrevention(spsNal));
        try {
            b.u(8); // the NAL header byte
            int profileIdc = b.u(8);
            b.u(8); // constraint_set flags + reserved_zero bits
            b.u(8); // level_idc
            b.ue(); // seq_parameter_set_id
            boolean high = profileIdc == 100 || profileIdc == 110 || profileIdc == 122
                    || profileIdc == 244 || profileIdc == 44 || profileIdc == 83 || profileIdc == 86
                    || profileIdc == 118 || profileIdc == 128 || profileIdc == 138 || profileIdc == 144;
            int chroma = 1;
            if (high) {
                chroma = b.ue(); // chroma_format_idc
                if (chroma == 3) b.u(1); // residual_colour_transform_flag (only when chroma_format_idc == 3)
                b.ue(); // bit_depth_luma_minus8
                b.ue(); // bit_depth_chroma_minus8
                b.u(1); // transform_bypass_flag
                if (b.u(1) != 0) { // seq_scaling_list_present_flag
                    int num = b.u(8); // num_scaling_list_present_in_sps
                    for (int i = 0; i < num; i++) {
                        int size = i < 6 ? 16 : 64;
                        if (b.u(1) == 0) { // scaling_list_pred_mode_flag == 0
                            for (int j = 0; j < size; j++) b.se(); // delta_scale
                        }
                    }
                    if (num < 12) b.u(1); // seq_scaling_list_enabled_flag
                }
            }
            b.ue(); // log2_max_frame_num_minus4
            int pocType = b.ue(); // pic_order_cnt_type
            if (pocType == 0) {
                b.ue(); // log2_max_poc_lsb_minus4
            } else if (pocType == 1) {
                b.u(1); // bottom_field_pic_order_in_frame_present_flag
                b.se(); // offset_for_non_ref_pic
                b.se(); // offset_for_top_to_bottom_field
                int cycle = b.ue(); // num_ref_frames_in_pic_order_cnt_cycle
                for (int i = 0; i < cycle; i++) b.se(); // offset_for_ref_frame[i]
            }
            b.ue(); // max_num_ref_frames
            b.u(1); // gaps_in_frame_num_value_allowed_flag
            int codedWidth = (b.ue() + 1) * 16;  // pic_width_in_mbs * 16
            int codedHeight = (b.ue() + 1) * 16; // pic_height_in_map_units * 16
            boolean frameMbsOnly = b.u(1) != 0;
            if (!frameMbsOnly) {
                codedHeight *= 2; // a map unit spans two fields
                b.u(1);      // mb_adaptive_frame_field_flag
            }
            b.u(1); // direct_8x8_inference_flag
            int cropLeft = 0, cropTop = 0, cropRight = codedWidth, cropBottom = codedHeight;
            if (b.u(1) != 0) { // frame_cropping_flag
                int left = b.ue(), right = b.ue(), top = b.ue(), bottom = b.ue();
                int stepX = (chroma == 1 || chroma == 2) ? 2 : 1;
                int stepY = (frameMbsOnly ? 1 : 2) * ((chroma == 1) ? 2 : 1);
                cropLeft = left * stepX;
                cropRight = codedWidth - right * stepX;
                cropTop = top * stepY;
                cropBottom = codedHeight - bottom * stepY;
            }
            int displayableWidth = cropRight - cropLeft;
            int displayableHeight = cropBottom - cropTop;
            return (displayableWidth > 0 && displayableHeight > 0)
                    ? new SpsParse(displayableWidth, displayableHeight, codedWidth, codedHeight,
                            cropLeft, cropTop, cropRight, cropBottom, b)
                    : null;
        } catch (RuntimeException e) {
            return null; // over-read or malformed SPS: let the caller fall back to its hint
        }
    }

    /** Removes the emulation-prevention 0x03 bytes inserted after two 0x00 bytes. */
    private static byte[] stripEmulationPrevention(byte[] nal) {
        byte[] out = new byte[nal.length];
        int n = 0, zeros = 0;
        for (int i = 0; i < nal.length; i++) {
            byte v = nal[i];
            if (zeros >= 2 && v == 0x03 && i + 1 < nal.length && nal[i + 1] <= 0x03) {
                zeros = 0;
                continue; // drop the prevention byte, keep the following one next round
            }
            out[n++] = v;
            zeros = v == 0 ? zeros + 1 : 0;
        }
        return n == nal.length ? nal : java.util.Arrays.copyOf(out, n);
    }

    static int[] spsSize(byte[] spsNal) {
        SpsParse p = parseSps(spsNal);
        return p == null ? null : new int[]{p.width, p.height};
    }

    /** The coded frame geometry of an H.264 SPS: {@code {codedWidth, codedHeight,
     *  cropLeft, cropTop, cropRight, cropBottom}} in pixels, where the crop rect
     *  (exclusive right/bottom) is the displayable area inside the coded frame, or
     *  null when the SPS cannot be parsed. */
    static int[] spsGeometry(byte[] spsNal) {
        SpsParse p = parseSps(spsNal);
        return p == null ? null : new int[]{p.codedWidth, p.codedHeight,
                p.cropLeft, p.cropTop, p.cropRight, p.cropBottom};
    }

    /**
     * The color aspects the SPS VUI describes, as
     * {@code {KEY_COLOR_RANGE, KEY_COLOR_STANDARD, KEY_COLOR_TRANSFER}} values, or null
     * when the SPS has no VUI / no video signal type. A component is -1 when the VUI
     * does not pin it down, so the caller can fall back per component.
     * <p>
     * Only the video_signal_type block is read; the rest of the VUI is not needed.
     * Primaries/matrix 1 is BT.709, 9 / 6 / 7 is BT.601 (525 vs 625 from the matrix
     * value); transfer 1 is BT.709 and 8 is SMPTE 170M (the 601 transfer).
     */
    static int[] spsColorAspects(byte[] spsNal) {
        SpsParse p = parseSps(spsNal);
        if (p == null) return null;
        try {
            if (p.bits.u(1) == 0) return null; // vui_parameters_present_flag
            if (p.bits.u(1) == 0) return null; // video_signal_type_present_flag
            p.bits.u(8); // video_format
            boolean fullRange = p.bits.u(1) != 0; // video_full_range_flag
            int range = fullRange ? MediaFormat.COLOR_RANGE_FULL : MediaFormat.COLOR_RANGE_LIMITED;
            int standard = -1, transfer = -1;
            if (p.bits.u(1) != 0) { // colour_description_present_flag
                int primaries = p.bits.ue();
                int tc = p.bits.ue();
                int matrix = p.bits.ue();
                if (primaries == 1 || matrix == 1) {
                    standard = MediaFormat.COLOR_STANDARD_BT709;
                    transfer = MediaFormat.COLOR_TRANSFER_SDR_VIDEO;
                } else if (primaries == 9 || matrix == 9 || matrix == 6 || matrix == 7) {
                    standard = matrix == 9 ? MediaFormat.COLOR_STANDARD_BT601_PAL
                            : MediaFormat.COLOR_STANDARD_BT601_NTSC;
                    transfer = MediaFormat.COLOR_TRANSFER_SDR_VIDEO;
                }
                if (tc == 1 || tc == 8) { // BT.709 / SMPTE 170M: both are SDR video transfer
                    transfer = MediaFormat.COLOR_TRANSFER_SDR_VIDEO;
                }
            }
            return new int[]{range, standard, transfer};
        } catch (RuntimeException e) {
            return null; // malformed VUI: the caller's defaults apply
        }
    }

    /** MSB-first bit reader over a byte array: fixed-width reads plus Exp-Golomb ue(v)/se(v). */
    private static final class Bits {
        private final byte[] d;
        private final int n; // total bits
        private int pos;     // index of the next bit to read

        Bits(byte[] d) { this.d = d; this.n = d.length * 8; }

        int u(int count) {
            int v = 0;
            for (int i = 0; i < count; i++) {
                v = (v << 1) | ((d[pos >> 3] >>> (7 - (pos & 7))) & 1);
                pos++;
            }
            return v;
        }

        int ue() {
            int zeros = 0;
            while (pos < n && u(1) == 0) zeros++;
            if (zeros == 0 || zeros > 30) return 0;
            return (1 << zeros) - 1 + u(zeros);
        }

        int se() {
            int v = ue();
            return v == 0 ? 0 : (v & 1) == 1 ? (v + 1) / 2 : -(v / 2);
        }
    }
}
