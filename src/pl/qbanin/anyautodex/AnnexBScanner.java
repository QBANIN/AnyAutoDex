package pl.qbanin.anyautodex;

/**
 * The Annex-B start-code scanner {@link DexStream} runs over the TS video bodies: a NAL
 * can span datagrams, so the trailing-zero and fragment-marker state survives between
 * {@link #feed} calls. A finished NAL goes to the sink only when the next NAL's header
 * byte arrives (or a fragment marker keeps the open NAL going), exactly as before.
 * Pure: no Android types, so it compiles and tests on a plain JVM (see {@code tools/test.sh}).
 */
public final class AnnexBScanner {
    /** Takes a finished NAL; the buffer is reused, so the sink copies what it keeps. */
    interface Sink {
        void nal(byte[] nal, int len);
    }

    private final Sink sink;
    private int zeros; // trailing zero bytes held back until the next byte decides (0-3)
    private byte[] nal = new byte[4096];
    private int nalLen;
    // Fragment-marker scanner state: after a 00 00 01 start code the NEXT byte decides
    // whether it is a fragment marker (C0 XX XX — bytes after it continue the open NAL)
    // or a real NAL start (flush the pending NAL). skipCount holds the bytes still to
    // skip after a marker (survives across datagrams when a marker straddles a boundary).
    private boolean afterStartCode;
    private int skipCount;

    public AnnexBScanner(Sink sink) {
        this.sink = sink;
    }

    /** A new stream: drop any half-scanned NAL and pending start-code state. */
    public void reset() {
        zeros = 0;
        nalLen = 0;
        afterStartCode = false;
        skipCount = 0;
    }

    public void feed(byte[] d, int off, int len) {
        for (int i = 0; i < len; i++) {
            int b = d[off + i] & 0xFF;
            if (skipCount > 0) { // skipping the bytes of a fragment marker
                skipCount--;
                continue;
            }
            if (b == 0) {
                afterStartCode = false; // a zero cannot follow a start code
                if (zeros < 3) zeros++;
                continue;
            }
            if (afterStartCode) { // the byte after a 00 00 01 start code
                afterStartCode = false;
                if (b == 0xC0) {
                    // A fragment marker (00 00 01 C0 XX XX): the bytes after it
                    // continue the NAL that was open before it — skip C0 and the
                    // 2-byte counter, and keep that NAL open (no flush).
                    skipCount = 2;
                } else {
                    // A real NAL start: the pending NAL is complete
                    flushNal();
                    appendNalByte(b);
                }
                continue;
            }
            if (zeros >= 2 && b == 1) { // a start code: the next byte decides
                afterStartCode = true;
                zeros = 0;
                continue;
            }
            for (int z = 0; z < zeros; z++) appendNalByte(0);
            zeros = 0;
            appendNalByte(b);
        }
    }

    private void appendNalByte(int b) {
        if (nalLen == nal.length) {
            byte[] nb = new byte[nal.length * 2];
            System.arraycopy(nal, 0, nb, 0, nalLen);
            nal = nb;
        }
        nal[nalLen++] = (byte) b;
    }

    private void flushNal() {
        if (nalLen > 0) {
            sink.nal(nal, nalLen);
            nalLen = 0;
        }
    }
}
