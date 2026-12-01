package com.mag.anyauto;

import android.media.MediaCodec;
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
 * The WFD wire format: a 12-byte RTP header (plus the CSRC addresses it claims), then one H.264
 * NAL unit, split with FU-A or combined with STAP-A as needed. The parameter sets come before
 * the first frame, so the codec (AVC, or HEVC if the phone sent it) is chosen from them.
 */
public final class DexStream {
    private static final String TAG = "AnyAuto";
    // NALs wait here between the packet and the codec's input buffer
    private static final int MAX_NALS = 8192;

    private final DatagramSocket sock;
    private final Surface out;
    private final int width, height;

    private Thread thread;
    private final ArrayDeque<byte[]> nals = new ArrayDeque<>();
    private MediaCodec codec;
    private volatile boolean running;
    private boolean codecFailed;

    // the in-flight FU-A
    private byte[] fu;
    private int fuLen;

    /**
     * @param sock  a socket already bound to the loopback port the activator will advertise;
     *              its packets are the DeX display's video
     * @param out   where the decoded frames go (the compositor's input surface)
     */
    public DexStream(DatagramSocket sock, Surface out, int width, int height) {
        this.sock = sock;
        this.out = out;
        this.width = width;
        this.height = height;
    }

    /** Runs until {@link #release()} (the socket close ends the loop). */
    public void start() {
        running = true;
        thread = new Thread(this::loop, "AnyDex-video");
        thread.setDaemon(true);
        thread.start();
        Log.d(TAG, "dex stream: receiving video on port " + sock.getLocalPort());
    }

    /** Stops the decoder and closes the socket; safe to call more than once. */
    public void release() {
        running = false;
        sock.close();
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
        thread = null;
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
            if (packet) parse(p.getData(), p.getOffset(), p.getLength());
            feed();
            pump(info);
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
            b.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 1);
            b.put(nal, 0, nal.length);
            c.queueInputBuffer(i, 0, nal.length + 4, 0, 0);
        }
    }

    /** One RTP datagram: header, then the payload's NAL unit(s). */
    private void parse(byte[] d, int off, int len) {
        if (len < 12) return;
        int cc = d[off] & 0x0F;
        int pad = d[off + 11] & 0xFF;
        int at = off + 12 + 4 * cc;
        int n = len - (at - off) - pad;
        if (n <= 0) return;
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
    private void emit(byte[] nal, int len) {
        if (len == 0) return;
        if (codec == null && !codecFailed) chooseCodec(nal[0] & 0x1F);
        if (codec == null) return; // not decodable, or the codec failed
        if (nals.size() >= MAX_NALS) nals.removeFirst();
        nals.addLast(nal);
    }

    /** AVC: SPS (7), PPS (8), IDR (5); HEVC: VPS (32), SPS (33), PPS (34), IRAP (19-21). */
    private void chooseCodec(int type) {
        String mime = null;
        if (type == 7 || type == 8 || type == 5) mime = "video/avc";
        else if (type == 32 || type == 33 || type == 34 || (type >= 19 && type <= 21)) mime = "video/hevc";
        if (mime == null) return;
        try {
            MediaFormat fmt = MediaFormat.createVideoFormat(mime, width, height);
            MediaCodec c = MediaCodec.createDecoderByType(mime);
            c.configure(fmt, out, null, 0);
            c.start();
            codec = c;
            Log.i(TAG, "dex stream: decoding " + mime + " " + width + "x" + height);
        } catch (Exception e) {
            Log.e(TAG, "dex stream: cannot decode: " + e, e);
            codecFailed = true;
            running = false;
        }
    }
}
