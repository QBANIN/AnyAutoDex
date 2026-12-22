package pl.qbanin.anyautodex;

/**
 * The H.264 SPS decisions {@link DexStream} makes before configuring its decoder: the
 * displayable and coded frame sizes, the crop rect, and the VUI color aspects. Pure: no
 * Android types, so it compiles and tests on a plain JVM (see {@code tools/test.sh}).
 * Extracted from {@code DexStream} verbatim; the color constants below are the
 * {@code android.media.MediaFormat} values they stand for (android-35).
 */
public final class Sps {
    static final int RANGE_FULL = 1;
    static final int RANGE_LIMITED = 2;
    static final int STANDARD_BT709 = 1;
    static final int STANDARD_BT601_NTSC = 4;
    static final int STANDARD_BT601_PAL = 2;
    static final int TRANSFER_SDR_VIDEO = 3;

    private Sps() {}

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
    static final class SpsParse {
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
    static byte[] stripEmulationPrevention(byte[] nal) {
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
            int range = fullRange ? RANGE_FULL : RANGE_LIMITED;
            int standard = -1, transfer = -1;
            if (p.bits.u(1) != 0) { // colour_description_present_flag
                int primaries = p.bits.ue();
                int tc = p.bits.ue();
                int matrix = p.bits.ue();
                if (primaries == 1 || matrix == 1) {
                    standard = STANDARD_BT709;
                    transfer = TRANSFER_SDR_VIDEO;
                } else if (primaries == 9 || matrix == 9 || matrix == 6 || matrix == 7) {
                    standard = matrix == 9 ? STANDARD_BT601_PAL
                            : STANDARD_BT601_NTSC;
                    transfer = TRANSFER_SDR_VIDEO;
                }
                if (tc == 1 || tc == 8) { // BT.709 / SMPTE 170M: both are SDR video transfer
                    transfer = TRANSFER_SDR_VIDEO;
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
