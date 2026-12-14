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
    private static final int TS_CHUNK = 188;
    private int abZeros; // trailing zero bytes held back until the next byte decides (0-3)
    private byte[] abNal = new byte[4096];
    private int abNalLen;
    private int framesPresented; // TEMP debug: first frames into the surface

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

    /** Runs until {@link #release()} (the socket close ends the loop). */
    public void start() {
        running = true;
        abZeros = 0;
        abNalLen = 0;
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
                Log.i(TAG, "dex status: rx=" + rxPackets + " queue=" + nals.size() + " nalBytes=" + nalBytes + " presented=" + framesPresented + " codec=" + (codec != null));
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
        }
    }

    private void feed() {
        MediaCodec c = codec;
        if (c == null) return;
        for (;;) {
            int i;
            try {
                i = c.dequeueInputBuffer(0);
            } catch (IllegalStateException e) {
                return;
            }
            if (i < 0) return;
            byte[] nal = nals.pollFirst();
            if (nal == null) {
                return; // leave the buffer and the NAL for the next pump
            }
            ByteBuffer b = c.getInputBuffer(i);
            if (b == null || b.capacity() < nal.length + 4) {
                nals.addFirst(nal);
                return; // leave the buffer and the NAL for the next pump
            }
            nalBytes -= nal.length;
            b.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 1);
            b.put(nal, 0, nal.length);
            c.queueInputBuffer(i, 0, nal.length + 4, 0, 0);
        }
    }

    /** One RTP datagram: header, then the payload's NAL unit(s). */
    private void parse(byte[] d, int off, int len) {
        if (len < 12) return;
        int cc = d[off] & 0x0F;
        // RTP: the padding count is the LAST byte of the packet, and only means
        // something when the P bit (0x20 of byte 0) is set. The stream uses P=0.
        // (d[off+11] is the SSRC's last byte — 0xEF for the activator's 0xDEADBEEF
        // — using it chopped 239 bytes off every NAL's tail and dropped small
        // packets such as the PPS entirely.)
        int pad = (d[off] & 0x20) != 0 ? (d[off + len - 1] & 0xFF) : 0;
        int at = off + 12 + 4 * cc;
        int n = len - (at - off) - pad;
        if (n <= 0) return;
        // Samsung's source does not use RFC 6184 (FU-A / STAP-A): the payload is N x 188-byte
        // chunks whose 184 data bytes continue the Annex-B stream across chunks.
        if (n >= TS_CHUNK && (d[at] & 0xFF) == 0x47) {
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

    /** The payload as N x 188-byte chunks; the data bytes continue the Annex-B stream. */
    private void parseTsChunks(byte[] d, int at, int n) {
        for (int c = 0; c + TS_CHUNK <= n; c += TS_CHUNK) {
            int s = at + c + 4; // data starts after the 4-byte chunk header
            int e = at + c + TS_CHUNK;
            while (e > s && (d[e - 1] & 0xFF) == 0x93) e--; // chunk-tail padding
            feedAnnexB(d, s, e - s);
        }
    }

    /** Stream bytes into the start-code scanner; finished NALs go to {@link #emit}. */
    private void feedAnnexB(byte[] d, int off, int len) {
        for (int i = 0; i < len; i++) {
            int b = d[off + i] & 0xFF;
            if (b == 0) {
                if (abZeros < 3) abZeros++;
                continue;
            }
            if (abZeros >= 2 && b == 1) { // a start code: the pending NAL is complete
                flushNal();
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
            // No size hint in the format: the prefs value (width x height) may disagree
            // with the actual bitstream (e.g. hint 1280x800 vs a 1920x1080 DeX stream)
            // and a mismatch makes Qualcomm QC2 reject every input buffer ("Unsupported
            // input buffer", zero output frames). The decoder takes the true size from
            // the SPS in csd-0.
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
            // Qualcomm's QC2 on Android 15 validates the format's color aspects and
            // rejects an all-unspecified one: native_configure throws IllegalArgumentException
            // with "expected specified color aspects (0:0:0:0)" logged just before. The DeX
            // stream is SDR: BT.709 standard, limited (MPEG) range.
            fmt.setInteger(MediaFormat.KEY_COLOR_RANGE, 1);      // 1 = limited (MPEG)
            fmt.setInteger(MediaFormat.KEY_COLOR_STANDARD, 1);   // 1 = BT.709

            MediaCodec c = tryDecodeLadder(mime, fmt);
            if (c == null) throw new IOException("no decoder accepted the format");
            c.start();
            if (!running) {
                c.release(); // released under us: don't publish it
                return;
            }
            codec = c;
            Log.i(TAG, "dex stream: decoding " + mime + " " + width + "x" + height);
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
        for (String name : order) {
            MediaCodec c = null;
            try {
                c = MediaCodec.createByCodecName(name);
                c.configure(fmt, out, null, 0);
                Log.i(TAG, "dex stream: decoder " + name);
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
}
