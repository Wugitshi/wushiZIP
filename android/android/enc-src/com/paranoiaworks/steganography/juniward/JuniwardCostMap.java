/*
 * J-UNIWARD Cost Map Computation
 * SPDX-License-Identifier: MIT
 *
 * Computes the J-UNIWARD distortion cost for each DCT coefficient
 * using Daubechies-8 wavelet decomposition. Matches the JavaScript
 * implementation in stego-worker.js exactly.
 */
package com.paranoiaworks.steganography.juniward;

/**
 * Computes the J-UNIWARD cost map for a JPEG image's luminance channel.
 * <p>
 * Pipeline:
 * <ol>
 *   <li>Precompute wavelet impact: IDCT of each DCT position × QT → cross-correlate with 3 filters</li>
 *   <li>Mirror-pad the spatial luminance image</li>
 *   <li>Compute reference wavelets via separable 2D cross-correlation</li>
 *   <li>Accumulate cost: Σ_f Σ_w |impact[f][pos][w]| / (|ref[f][block][w]| + σ)</li>
 * </ol>
 */
public final class JuniwardCostMap {

    private JuniwardCostMap() {}

    private static final int FLT = Daubechies8.FILTER_LEN;   // 16
    private static final int RESP = Daubechies8.RESPONSE_LEN; // 23
    private static final double SIGMA = Daubechies8.SIGMA;
    private static final double WET_COST = Daubechies8.WET_COST;

    /**
     * Precompute wavelet impact for all 64 DCT positions × 3 filters.
     * <p>
     * For each position (0–63), computes the spatial impact (IDCT of unit coefficient
     * scaled by the quantization table value), then cross-correlates with each of the
     * 3 Daubechies-8 2D filters to produce a 23×23 absolute response.
     *
     * @param quantTable 64-element luminance quantization table (raster order)
     * @return double[3 * 64 * 529] packed as [filter][position][response]
     */
    public static double[] precomputeWaveletImpact(int[] quantTable) {
        double[] result = new double[3 * 64 * RESP * RESP];
        double[] block = new double[64];
        double[] spatial = new double[64];

        for (int pos = 0; pos < 64; pos++) {
            // IDCT of unit coefficient at position pos, scaled by quant table
            java.util.Arrays.fill(block, 0.0);
            block[pos] = 1.0;
            InverseDct.idct8x8(block, spatial);
            double qt = quantTable[pos];
            for (int i = 0; i < 64; i++) spatial[i] *= qt;

            // Full 2D cross-correlation of 8×8 spatial with each 16×16 filter → 23×23 output
            // correlate2d(a, v, mode='full'): output[k,l] = Σ a[i,j] * v[i-k+(M-1), j-l+(N-1)]
            // Equivalently: Σ_{fr,fc} spatial[fr + k - (FLT-1), fc + l - (FLT-1)] * filter[fr, fc]
            for (int f = 0; f < 3; f++) {
                double[] filter = Daubechies8.FILTERS[f];
                int base = (f * 64 + pos) * RESP * RESP;
                for (int or_ = 0; or_ < RESP; or_++) {
                    for (int oc = 0; oc < RESP; oc++) {
                        double sum = 0;
                        for (int fr = 0; fr < FLT; fr++) {
                            int sr = fr + or_ - (FLT - 1); // cross-correlation spatial row
                            if (sr < 0 || sr >= 8) continue;
                            for (int fc = 0; fc < FLT; fc++) {
                                int sc = fc + oc - (FLT - 1); // cross-correlation spatial col
                                if (sc < 0 || sc >= 8) continue;
                                sum += spatial[sr * 8 + sc] * filter[fr * 16 + fc];
                            }
                        }
                        result[base + or_ * RESP + oc] = Math.abs(sum);
                    }
                }
            }
        }
        return result;
    }

    /**
     * Mirror-pad a 2D array symmetrically by {@code pad} pixels on each side.
     *
     * @param src    source array (width × height, row-major)
     * @param width  source width
     * @param height source height
     * @param pad    padding amount
     * @return padded array ((width+2*pad) × (height+2*pad), row-major)
     */
    public static double[] mirrorPad2D(double[] src, int width, int height, int pad) {
        int pw = width + 2 * pad, ph = height + 2 * pad;
        double[] dst = new double[pw * ph];
        for (int r = 0; r < ph; r++) {
            int sr = r - pad;
            if (sr < 0) sr = -sr - 1;
            if (sr >= height) sr = 2 * height - sr - 1;
            for (int c = 0; c < pw; c++) {
                int sc = c - pad;
                if (sc < 0) sc = -sc - 1;
                if (sc >= width) sc = 2 * width - sc - 1;
                dst[r * pw + c] = src[sr * width + sc];
            }
        }
        return dst;
    }

    /**
     * Separable 2D cross-correlation using 1D filter pair.
     * Equivalent to scipy.signal.correlate2d(padded, filter_2d, mode='same', boundary='fill').
     *
     * @param padded    input image (pw × ph, row-major)
     * @param pw        padded width
     * @param ph        padded height
     * @param rowFilter row filter (applied in column pass)
     * @param colFilter column filter (applied in row pass)
     * @param fltLen    filter length
     * @return output array same size as input (pw × ph)
     */
    public static double[] separableConvolve2D(double[] padded, int pw, int ph,
                                               double[] rowFilter, double[] colFilter, int fltLen) {
        // Row pass: correlate each row with colFilter
        double[] temp = new double[pw * ph];
        int half = (fltLen - 1) >> 1; // (M-1)/2, matches scipy.signal.correlate2d mode='same' boundary='fill'
        for (int r = 0; r < ph; r++) {
            for (int c = 0; c < pw; c++) {
                double sum = 0;
                for (int k = 0; k < fltLen; k++) {
                    int cc = c - half + k;
                    if (cc >= 0 && cc < pw) sum += padded[r * pw + cc] * colFilter[k];
                }
                temp[r * pw + c] = sum;
            }
        }
        // Column pass: correlate each column with rowFilter
        double[] out = new double[pw * ph];
        for (int c = 0; c < pw; c++) {
            for (int r = 0; r < ph; r++) {
                double sum = 0;
                for (int k = 0; k < fltLen; k++) {
                    int rr = r - half + k;
                    if (rr >= 0 && rr < ph) sum += temp[rr * pw + c] * rowFilter[k];
                }
                out[r * pw + c] = sum;
            }
        }
        return out;
    }

    /**
     * Compute J-UNIWARD costs for all coefficients.
     * <p>
     * The cost array has one entry per coefficient in the flat MCU-order array.
     * DC coefficients (position 0 in each block) get {@link Daubechies8#WET_COST}.
     * Cb/Cr blocks get {@link Daubechies8#WET_COST} (luminance-only embedding).
     *
     * @param coeffCount total number of coefficients
     * @param spatialY   luminance spatial pixels (yWidth × yHeight, row-major)
     * @param yWidth     luminance width in pixels
     * @param yHeight    luminance height in pixels
     * @param quantTable 64-element luminance quantization table (raster order)
     * @return double[coeffCount] cost per coefficient
     */
    public static double[] computeCosts(int coeffCount, double[] spatialY,
                                        int yWidth, int yHeight, int[] quantTable) {
        double[] costs = new double[coeffCount];
        java.util.Arrays.fill(costs, WET_COST);

        // Precompute wavelet impact (depends only on quant table)
        double[] waveletImpact = precomputeWaveletImpact(quantTable);

        // Mirror-pad the spatial luminance image
        int pad = 16;
        double[] padded = mirrorPad2D(spatialY, yWidth, yHeight, pad);
        int pw = yWidth + 2 * pad, ph = yHeight + 2 * pad;

        // Compute reference wavelet coefficients for each filter using separable convolution
        double[][] refWavelets = new double[3][];
        for (int f = 0; f < 3; f++) {
            refWavelets[f] = separableConvolve2D(padded, pw, ph,
                    Daubechies8.ROW_FILTERS[f], Daubechies8.COL_FILTERS[f], FLT);
        }

        // Number of 8×8 luminance blocks
        int blocksW = (yWidth + 7) / 8;
        int blocksH = (yHeight + 7) / 8;

        // MCU dimensions (4:2:0: Y has hsamp=2, vsamp=2)
        int mcuW = (blocksW + 1) / 2;
        int mcuH = (blocksH + 1) / 2;
        // Coefficients per MCU: 4×64(Y) + 64(Cb) + 64(Cr) = 384
        int coeffPerMCU = (4 + 1 + 1) * 64;

        for (int mbr = 0; mbr < mcuH; mbr++) {
            for (int mbc = 0; mbc < mcuW; mbc++) {
                // 4 Y-blocks in this MCU
                for (int vi = 0; vi < 2; vi++) {
                    for (int hi = 0; hi < 2; hi++) {
                        int by = mbr * 2 + vi;  // block row in luminance grid
                        int bx = mbc * 2 + hi;  // block col in luminance grid
                        if (by >= blocksH || bx >= blocksW) continue;

                        // Coefficient index for this Y-block in the flat array
                        int mcuIdx = mbr * mcuW + mbc;
                        int yBlockInMCU = vi * 2 + hi; // 0,1,2,3
                        int coeffBase = mcuIdx * coeffPerMCU + yBlockInMCU * 64;

                        // Reference wavelet window: 23×23 centered on this 8×8 block
                        // With half=(fltLen-1)>>1=7, output[c] depends on input[c-7..c+8].
                        // A spatial pixel p affects output rows [p-8, p+7], so window starts at p-8.
                        int wy0 = by * 8 + pad - 8;
                        int wx0 = bx * 8 + pad - 8;

                        for (int pos = 0; pos < 64; pos++) {
                            if (pos == 0) continue; // Skip DC — always wet

                            double totalCost = 0;
                            for (int f = 0; f < 3; f++) {
                                double[] refW = refWavelets[f];
                                int impBase = (f * 64 + pos) * RESP * RESP;
                                double sum = 0;
                                for (int wr = 0; wr < RESP; wr++) {
                                    int refRow = wy0 + wr;
                                    if (refRow < 0 || refRow >= ph) continue;
                                    for (int wc = 0; wc < RESP; wc++) {
                                        int refCol = wx0 + wc;
                                        if (refCol < 0 || refCol >= pw) continue;
                                        double impact = waveletImpact[impBase + wr * RESP + wc];
                                        double refVal = Math.abs(refW[refRow * pw + refCol]);
                                        sum += impact / (refVal + SIGMA);
                                    }
                                }
                                totalCost += sum;
                            }
                            costs[coeffBase + pos] = totalCost;
                        }
                    }
                }

                // Cb/Cr blocks: leave at WET_COST (luminance-only embedding).
                // Chroma embedding without proper wavelet costs is trivially detectable.
            }
        }

        return costs;
    }
}
