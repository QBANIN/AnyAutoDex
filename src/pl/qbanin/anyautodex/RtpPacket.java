package pl.qbanin.anyautodex;

/**
 * The header decisions {@link DexStream} makes before touching an RTP payload or a TS chunk.
 * Pure: no Android types, so it compiles and tests on a plain JVM (see {@code tools/test.sh}).
 *
 * <p>The WFD wire format: a 12-byte RTP header (plus 4 bytes per CSRC), then the payload as
 * N x 188-byte TS chunks. Each chunk is a 4-byte header ({@code 0x47} plus three metadata
 * bytes) followed by 184 bytes of the H.264 Annex-B stream.
 */
final class RtpPacket {
    static final int TS_CHUNK = 188;
    static final int VIDEO_PID = 0x1011;

    private RtpPacket() {
    }

    /** Offset of the payload in a datagram, or -1 when too short for the 12-byte header. */
    static int payloadOffset(byte[] d, int off, int len) {
        if (len < 12) return -1;
        return off + 12 + 4 * (d[off] & 0x0F); // 4 bytes per CSRC
    }

    /**
     * Padding bytes at the payload tail: only when the P bit (0x20 of byte 0) is set, then
     * the LAST byte of the packet is the count. The stream uses P=0, so this is usually 0;
     * reading {@code d[off + 11]} (the SSRC's last byte, 0xEF for 0xDEADBEEF) instead chopped
     * 239 bytes off every NAL's tail and dropped small packets such as the PPS entirely.
     */
    static int padding(byte[] d, int off, int len) {
        if (len <= 0) return 0;
        return (d[off] & 0x20) != 0 ? (d[off + len - 1] & 0xFF) : 0;
    }

    /** Payload length after header and padding; &lt;= 0 means nothing to parse. */
    static int payloadLength(byte[] d, int off, int len) {
        int at = payloadOffset(d, off, len);
        if (at < 0) return 0;
        return len - (at - off) - padding(d, off, len);
    }

    /** True when the payload looks like TS chunks (at least one full chunk, sync byte 0x47). */
    static boolean isTsPayload(byte[] d, int at, int n) {
        return n >= TS_CHUNK && (d[at] & 0xFF) == 0x47;
    }

    /** The TS packet's PID, or -1 when the chunk does not start with the sync byte. */
    static int tsPid(byte[] d, int chunkOff) {
        if ((d[chunkOff] & 0xFF) != 0x47) return -1;
        return ((d[chunkOff + 1] & 0x1F) << 8) | (d[chunkOff + 2] & 0xFF);
    }

    /**
     * Offset of a TS chunk's payload within the 188-byte chunk, or -1 when the chunk has none:
     * no sync byte, AFC=2 (adaptation only), AFC=0 (reserved), or an AFC=3 adaptation field
     * that leaves no payload. AFC is byte 3, bits 7-6; AFC=3's payload starts after the
     * length byte plus {@code adaptation_field_length} bytes.
     */
    static int tsPayloadOffset(byte[] d, int chunkOff) {
        if ((d[chunkOff] & 0xFF) != 0x47) return -1;
        int afc = ((d[chunkOff + 3] & 0xFF) >> 4) & 0x03;
        if (afc == 1) return 4;
        if (afc == 3) {
            int payloadOff = 5 + (d[chunkOff + 4] & 0xFF);
            return payloadOff > TS_CHUNK ? -1 : payloadOff;
        }
        return -1;
    }
}
