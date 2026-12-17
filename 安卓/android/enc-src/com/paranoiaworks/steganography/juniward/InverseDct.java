package com.paranoiaworks.steganography.juniward;

/**
 * Standard 8x8 Inverse Discrete Cosine Transform (IDCT).
 * <p>
 * AAN-style separable IDCT: column pass first, then row pass.
 * Matches the JavaScript {@code inverseDct8x8} function in stego-worker.js.
 */
public final class InverseDct {

    private static final double C1 = 0.980785280;
    private static final double C2 = 0.923879533;
    private static final double C3 = 0.831469612;
    private static final double C4 = 0.707106781;
    private static final double C5 = 0.555570233;
    private static final double C6 = 0.382683432;
    private static final double C7 = 0.195090322;

    private InverseDct() {
        // utility class -- not instantiable
    }

    /**
     * Compute 8x8 IDCT in-place.
     *
     * @param block input DCT coefficients (64 doubles, row-major)
     * @param out   output spatial domain (64 doubles, row-major)
     */
    public static void idct8x8(double[] block, double[] out) {
        double[] tmp = new double[64];

        // Column pass
        for (int c = 0; c < 8; c++) {
            double s0 = block[c];
            double s1 = block[8 + c];
            double s2 = block[16 + c];
            double s3 = block[24 + c];
            double s4 = block[32 + c];
            double s5 = block[40 + c];
            double s6 = block[48 + c];
            double s7 = block[56 + c];

            double p0 = (s0 + s4) * C4;
            double p1 = (s0 - s4) * C4;
            double p2 = s2 * C6 - s6 * C2;
            double p3 = s2 * C2 + s6 * C6;

            double a0 = p0 + p3;
            double a3 = p0 - p3;
            double a1 = p1 + p2;
            double a2 = p1 - p2;

            double q0 = s1 * C7 - s3 * C5 + s5 * C3 - s7 * C1;
            double q1 = s1 * C5 - s3 * C1 + s5 * C7 + s7 * C3;
            double q2 = s1 * C3 - s3 * C7 - s5 * C1 - s7 * C5;
            double q3 = s1 * C1 + s3 * C3 + s5 * C5 + s7 * C7;

            tmp[c]      = a0 + q3;
            tmp[56 + c] = a0 - q3;
            tmp[8 + c]  = a1 + q2;
            tmp[48 + c] = a1 - q2;
            tmp[16 + c] = a2 + q1;
            tmp[40 + c] = a2 - q1;
            tmp[24 + c] = a3 + q0;
            tmp[32 + c] = a3 - q0;
        }

        // Row pass
        for (int r = 0; r < 8; r++) {
            int o = r * 8;

            double s0 = tmp[o];
            double s1 = tmp[o + 1];
            double s2 = tmp[o + 2];
            double s3 = tmp[o + 3];
            double s4 = tmp[o + 4];
            double s5 = tmp[o + 5];
            double s6 = tmp[o + 6];
            double s7 = tmp[o + 7];

            double p0 = (s0 + s4) * C4;
            double p1 = (s0 - s4) * C4;
            double p2 = s2 * C6 - s6 * C2;
            double p3 = s2 * C2 + s6 * C6;

            double a0 = p0 + p3;
            double a3 = p0 - p3;
            double a1 = p1 + p2;
            double a2 = p1 - p2;

            double q0 = s1 * C7 - s3 * C5 + s5 * C3 - s7 * C1;
            double q1 = s1 * C5 - s3 * C1 + s5 * C7 + s7 * C3;
            double q2 = s1 * C3 - s3 * C7 - s5 * C1 - s7 * C5;
            double q3 = s1 * C1 + s3 * C3 + s5 * C5 + s7 * C7;

            out[o]     = (a0 + q3) * 0.25;
            out[o + 7] = (a0 - q3) * 0.25;
            out[o + 1] = (a1 + q2) * 0.25;
            out[o + 6] = (a1 - q2) * 0.25;
            out[o + 2] = (a2 + q1) * 0.25;
            out[o + 5] = (a2 - q1) * 0.25;
            out[o + 3] = (a3 + q0) * 0.25;
            out[o + 4] = (a3 - q0) * 0.25;
        }
    }
}
