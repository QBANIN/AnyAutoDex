package pl.qbanin.anyautodex;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;

import java.io.Closeable;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;

/**
 * The sound behind the fake WFD connection: binds the audio port advertised in the RTSP
 * SETUP response and plays whatever the phone's WFD source puts on it. This is how the
 * DeX desktop's audio reaches the car — during an Android Auto session the phone's
 * audio stack routes media audio to the car over Bluetooth A2DP (docs/dex-audio.md).
 * <p>
 * The wire format is the same as for video: a 12-byte RTP header (plus the CSRC
 * addresses it claims), then the payload. The source picks the codec out of the ones
 * advertised ({@code wfd_audio_codecs: LPCM ..., AAC ...}); we detect it from the first
 * payload instead of asking — an ADTS sync word means AAC (decoded with
 * {@link MediaCodec}), anything else is treated as raw LPCM.
 * <p>
 * If the decode path fails to initialize or repeatedly errors, we fall back to
 * drain-only (drop the payloads) so the audio side can never destabilize the session
 * or the video.
 */
public final class DexAudio implements Closeable {
    private static final String TAG = "AnyAutoDex.shell";

    private static final String AAC_MIME = "audio/mp4a-latm";
    private static final int AAC_FALLBACK_RATE = 48000;

    // The advertised LPCM descriptor (00000003) carries no rate/channels/bit-depth, so
    // assume the most likely WFD format; a wrong rate plays at the wrong pitch/speed.
    // The on-device capture in docs/dex-audio.md can correct this assumption.
    private static final int LPCM_RATE = 48000;

    // ADTS sampling-frequency index tables (index 13 is reserved in both).
    private static final int[] FREQ_MPEG4 = {48000, 44100, 32000, 24000, 22050, 16000, 12000,
            11025, 8820, 8000, 7350, 6400, 5512, 4800, 4410, 3850, 3200, 2940, 2650, 2400,
            2205, 1920, 1760, 1470, 1320, 1150, 1024};
    private static final int[] FREQ_MPEG2 = {44100, 48000, 32000, 36000, 22050, 24000,
            16000, 18000, 11025, 12000, 8000, 9000, 6000};

    private final DatagramSocket socket;

    /** Binds the port and starts the receive-decode-play thread. */
    public DexAudio(int port) throws Exception {
        socket = new DatagramSocket(port, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(this::run, "AnyDex-audio-" + port);
        t.setDaemon(true);
        t.start();
    }

    /** Closes the socket; the thread notices on its next receive and releases the rest. */
    @Override
    public void close() {
        try {
            socket.close();
        } catch (Exception ignored) {
        }
    }

    private void run() {
        byte[] buf = new byte[16384];
        DatagramPacket dp = new DatagramPacket(buf, buf.length);
        MediaCodec decoder = null;
        AudioTrack track = null;
        boolean aac = false;
        boolean decided = false;
        boolean drainOnly = false;
        int errors = 0;
        try {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    socket.receive(dp);
                } catch (Exception e) {
                    break; // the socket was closed by close()
                }
                int len = dp.getLength();
                if (len < 12) continue;
                // The same header rules DexStream uses for video: 12 bytes, plus 4 per
                // CSRC address the header claims, minus the padding count it carries.
                int cc = buf[0] & 0x0F;
                int pad = buf[11] & 0xFF;
                int at = 12 + 4 * cc;
                int n = len - at - pad;
                if (n <= 0) continue;

                if (!decided) {
                    decided = true;
                    aac = isAdts(buf, at);
                    int rate = aac ? adtsRate(buf, at) : LPCM_RATE;
                    try {
                        int min = AudioTrack.getMinBufferSize(rate,
                                AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
                        track = new AudioTrack.Builder()
                                .setAudioAttributes(new AudioAttributes.Builder()
                                        .setUsage(AudioAttributes.USAGE_MEDIA)
                                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                        .build())
                                .setAudioFormat(new AudioFormat.Builder()
                                        .setSampleRate(rate)
                                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                        .build())
                                .setBufferSizeInBytes(Math.max(min, 1) * 4)
                                .setTransferMode(AudioTrack.MODE_STREAM)
                                .build();
                        track.play();
                        if (aac) {
                            decoder = MediaCodec.createDecoderByType(AAC_MIME);
                            decoder.configure(
                                    MediaFormat.createAudioFormat(AAC_MIME, rate, 2), null, null, 0);
                            decoder.start();
                            Log.i(TAG, "dex audio: AAC (ADTS), " + rate + " Hz");
                        } else {
                            Log.i(TAG, "dex audio: LPCM, assuming " + LPCM_RATE + " Hz 16-bit stereo");
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "dex audio: init failed (" + e.getMessage() + "); draining");
                        drainOnly = true;
                    }
                }

                if (drainOnly || track == null) continue;

                try {
                    if (aac) {
                        feedAac(decoder, track, buf, at, n);
                    } else {
                        track.write(buf, at, n);
                    }
                } catch (Exception e) {
                    if (++errors >= 5) {
                        Log.w(TAG, "dex audio: repeated errors (" + e.getMessage()
                                + "); falling back to drain-only");
                        drainOnly = true;
                    }
                }
            }
        } finally {
            if (decoder != null) {
                try {
                    decoder.stop();
                } catch (Exception ignored) {
                }
                decoder.release();
            }
            if (track != null) {
                try {
                    track.stop();
                } catch (Exception ignored) {
                }
                track.release();
            }
        }
    }

    /** Feeds one ADTS frame to the decoder and plays everything it decodes from it. */
    private static void feedAac(MediaCodec decoder, AudioTrack track, byte[] d, int off, int len) {
        int idx = decoder.dequeueInputBuffer(10000); // 10 ms; -2 = no room yet
        if (idx >= 0) {
            ByteBuffer in = decoder.getInputBuffer(idx);
            in.clear();
            in.put(d, off, len);
            decoder.queueInputBuffer(idx, 0, len, 0, 0);
        } else if (idx < -1) {
            throw new IllegalStateException("decoder input buffer error " + idx);
        }
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int out = decoder.dequeueOutputBuffer(info, 0);
            if (out < 0) break;
            ByteBuffer o = decoder.getOutputBuffer(out);
            if (o != null && info.size > 0) {
                byte[] pcm = new byte[info.size];
                o.position(info.offset).get(pcm, 0, info.size);
                track.write(pcm, 0, info.size);
            }
            decoder.releaseOutputBuffer(out, false);
        }
    }

    // The first payload decides the codec: an ADTS sync word (0xFF, then a top nibble
    // of 0xF on the next byte) is AAC-in-ADTS; anything else is raw LPCM.
    private static boolean isAdts(byte[] d, int off) {
        return (d[off] & 0xFF) == 0xFF && (d[off + 1] & 0xF0) == 0xF0;
    }

    // The sampling frequency the ADTS header declares (MPEG-4 or MPEG-2 table, by the
    // version bit); the fallback when the index is out of range.
    private static int adtsRate(byte[] d, int off) {
        boolean mpeg4 = (d[off + 1] & 0x08) != 0; // the ID bit of the ADTS header
        int[] table = mpeg4 ? FREQ_MPEG4 : FREQ_MPEG2;
        int idx = (d[off + 2] >> 2) & 0x0F;
        return idx < table.length ? table[idx] : AAC_FALLBACK_RATE;
    }
}
