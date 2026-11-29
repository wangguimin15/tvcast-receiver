package com.tvcast.receiver.miracast;

/** Minimal H.264 SPS parser: only recovers the coded picture size (with cropping). */
final class H264Sps {

    static final class Size {
        final int width;
        final int height;

        Size(int width, int height) {
            this.width = width;
            this.height = height;
        }
    }

    static Size parse(byte[] sps) {
        try {
            BitReader r = new BitReader(strip(sps));
            r.u(1);                       // forbidden_zero_bit
            int nalRefIdc = r.u(2);
            int nalType = r.u(5);
            if (nalType != 7) {
                return null;
            }
            int profile = r.u(8);
            r.u(8);                       // constraint flags
            r.u(8);                       // level_idc
            r.ue();                       // seq_parameter_set_id
            int chromaFormatIdc = 1;
            if (profile == 100 || profile == 110 || profile == 122 || profile == 244
                    || profile == 44 || profile == 83 || profile == 86 || profile == 118
                    || profile == 128 || profile == 138 || profile == 139 || profile == 134) {
                chromaFormatIdc = r.ue();
                if (chromaFormatIdc == 3) {
                    r.u(1);
                }
                r.ue();                   // bit_depth_luma_minus8
                r.ue();                   // bit_depth_chroma_minus8
                r.u(1);                   // qpprime_y_zero_transform_bypass_flag
                if (r.u(1) == 1) {        // seq_scaling_matrix_present_flag
                    int count = chromaFormatIdc != 3 ? 8 : 12;
                    for (int i = 0; i < count; i++) {
                        if (r.u(1) == 1) {
                            skipScalingList(r, i < 6 ? 16 : 64);
                        }
                    }
                }
            }
            r.ue();                       // log2_max_frame_num_minus4
            int pocType = r.ue();
            if (pocType == 0) {
                r.ue();
            } else if (pocType == 1) {
                r.u(1);
                r.se();
                r.se();
                int n = r.ue();
                for (int i = 0; i < n; i++) {
                    r.se();
                }
            }
            r.ue();                       // max_num_ref_frames
            r.u(1);                       // gaps_in_frame_num_value_allowed_flag
            int widthMbs = r.ue() + 1;
            int heightMapUnits = r.ue() + 1;
            boolean frameMbsOnly = r.u(1) == 1;
            if (!frameMbsOnly) {
                r.u(1);
            }
            r.u(1);                       // direct_8x8_inference_flag
            int cropLeft = 0;
            int cropRight = 0;
            int cropTop = 0;
            int cropBottom = 0;
            if (r.u(1) == 1) {
                cropLeft = r.ue();
                cropRight = r.ue();
                cropTop = r.ue();
                cropBottom = r.ue();
            }
            int width = widthMbs * 16;
            int height = heightMapUnits * 16 * (frameMbsOnly ? 1 : 2);
            int chromaArrayType = chromaFormatIdc;
            int cropUnitX = chromaArrayType == 0 ? 1 : (chromaArrayType == 3 ? 1 : 2);
            int cropUnitY = (chromaArrayType == 0 ? 1 : (chromaArrayType == 3 ? 1 : 2))
                    * (frameMbsOnly ? 1 : 2);
            width -= (cropLeft + cropRight) * cropUnitX;
            height -= (cropTop + cropBottom) * cropUnitY;
            if (width <= 0 || height <= 0 || width > 8192 || height > 8192) {
                return null;
            }
            return new Size(width, height);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void skipScalingList(BitReader r, int size) {
        int lastScale = 8;
        int nextScale = 8;
        for (int i = 0; i < size; i++) {
            if (nextScale != 0) {
                int delta = r.se();
                nextScale = (lastScale + delta + 256) % 256;
            }
            lastScale = nextScale == 0 ? lastScale : nextScale;
        }
    }

    private static byte[] strip(byte[] nal) {
        if (nal.length > 4 && nal[0] == 0 && nal[1] == 0 && nal[2] == 0 && nal[3] == 1) {
            byte[] out = new byte[nal.length - 4];
            System.arraycopy(nal, 4, out, 0, out.length);
            return out;
        }
        if (nal.length > 3 && nal[0] == 0 && nal[1] == 0 && nal[2] == 1) {
            byte[] out = new byte[nal.length - 3];
            System.arraycopy(nal, 3, out, 0, out.length);
            return out;
        }
        return nal;
    }

    private static final class BitReader {
        private final byte[] data;
        private int pos;
        private int bit;

        BitReader(byte[] data) {
            this.data = data;
        }

        int u(int n) {
            int value = 0;
            for (int i = 0; i < n; i++) {
                value = (value << 1) | bit();
            }
            return value;
        }

        private int bit() {
            if (pos >= data.length) {
                return 0;
            }
            int b = (data[pos] >> (7 - bit)) & 1;
            bit++;
            if (bit == 8) {
                bit = 0;
                pos++;
            }
            return b;
        }

        int ue() {
            int zeros = 0;
            while (bit() == 0) {
                zeros++;
                if (zeros > 32) {
                    throw new IllegalStateException("bad exp-golomb");
                }
            }
            return (1 << zeros) - 1 + (zeros == 0 ? 0 : u(zeros));
        }

        int se() {
            int v = ue();
            return (v & 1) == 1 ? (v + 1) / 2 : -(v / 2);
        }
    }
}
