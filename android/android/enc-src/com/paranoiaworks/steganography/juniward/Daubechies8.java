package com.paranoiaworks.steganography.juniward;

/**
 * Daubechies-8 wavelet filter constants for J-UNIWARD steganography.
 *
 * Provides the 16-tap high-pass and low-pass decomposition filters,
 * three 16x16 2D wavelet filters (LH, HL, HH subbands), and
 * associated constants matching the JavaScript stego-worker.js implementation.
 */
public final class Daubechies8 {

    private Daubechies8() {}

    /** Length of the 1D wavelet filters. */
    public static final int FILTER_LEN = 16;

    /** Length of the wavelet response window (8 + 16 - 1). */
    public static final int RESPONSE_LEN = 23;

    /** Noise variance parameter: 2^-6. */
    public static final double SIGMA = 0.015625;

    /** Cost assigned to unembeddable (wet) coefficients. */
    public static final double WET_COST = 1e13;

    /** 16-tap high-pass decomposition filter. */
    public static final double[] HPDF = {
        -0.0544158422,  0.3128715909, -0.6756307363,  0.5853546837,
         0.0158291053, -0.2840155430, -0.0004724846,  0.1287474266,
         0.0173693010, -0.0440882539, -0.0139810279,  0.0087460940,
         0.0048703530, -0.0003917404, -0.0006754494, -0.0001174768
    };

    /** 16-tap low-pass decomposition filter, derived from HPDF. */
    public static final double[] LPDF = new double[16];

    /**
     * Three 16x16 2D wavelet filters stored in row-major order.
     * <ul>
     *   <li>FILTERS[0] = LPDF (rows) x HPDF (cols) -- LH subband</li>
     *   <li>FILTERS[1] = HPDF (rows) x LPDF (cols) -- HL subband</li>
     *   <li>FILTERS[2] = HPDF (rows) x HPDF (cols) -- HH subband</li>
     * </ul>
     */
    public static final double[][] FILTERS = new double[3][256];

    /** Row filter for each subband: {LPDF, HPDF, HPDF}. */
    public static final double[][] ROW_FILTERS = new double[3][];

    /** Column filter for each subband: {HPDF, LPDF, HPDF}. */
    public static final double[][] COL_FILTERS = new double[3][];

    static {
        // Derive LPDF from HPDF: LPDF[i] = (-1)^(i+1) * HPDF[15 - i]
        // Equivalently: sign is +1 when i is even, -1 when i is odd.
        for (int i = 0; i < 16; i++) {
            LPDF[i] = ((i & 1) != 0 ? -1 : 1) * HPDF[15 - i];
        }

        // Build 2D filters as outer products of 1D filters
        for (int r = 0; r < 16; r++) {
            for (int c = 0; c < 16; c++) {
                FILTERS[0][r * 16 + c] = LPDF[r] * HPDF[c];  // LH
                FILTERS[1][r * 16 + c] = HPDF[r] * LPDF[c];  // HL
                FILTERS[2][r * 16 + c] = HPDF[r] * HPDF[c];  // HH
            }
        }

        // Assign separable row/column filters per subband
        ROW_FILTERS[0] = LPDF;
        ROW_FILTERS[1] = HPDF;
        ROW_FILTERS[2] = HPDF;

        COL_FILTERS[0] = HPDF;
        COL_FILTERS[1] = LPDF;
        COL_FILTERS[2] = HPDF;
    }
}
