/*
 * J-UNIWARD + STC Steganographic Algorithm
 * SPDX-License-Identifier: MIT
 *
 * Orchestrates the full J-UNIWARD cost-based embedding/extraction pipeline
 * using Syndrome-Trellis Codes (STC) for optimal embedding efficiency.
 */
package com.paranoiaworks.steganography.stego;

import com.paranoiaworks.steganography.core.F5Permutation;
import com.paranoiaworks.steganography.crypto.F5Random;
import com.paranoiaworks.steganography.jpeg.JpegConstants;
import com.paranoiaworks.steganography.juniward.JuniwardCostMap;
import com.paranoiaworks.steganography.stc.StcEmbed;
import com.paranoiaworks.steganography.stc.StcExtract;

/**
 * J-UNIWARD steganographic algorithm with STC embedding.
 *
 * <p>Embedding pipeline:
 * <ol>
 *   <li>Compute J-UNIWARD cost map from spatial luminance and quantization table</li>
 *   <li>Build embeddable coefficient list using F5 permutation (skip DC and zeros)</li>
 *   <li>Embed 32-bit header via simple LSB overwrite</li>
 *   <li>Generate STC sub-columns from PRNG</li>
 *   <li>STC embed payload using trellis-coded embedding</li>
 *   <li>Apply flips to coefficients</li>
 * </ol>
 *
 * <p>Extraction pipeline:
 * <ol>
 *   <li>Permute and collect embeddable LSBs (with DE_ZIGZAG remapping)</li>
 *   <li>Extract 32-bit header</li>
 *   <li>Generate STC sub-columns from PRNG</li>
 *   <li>STC extract payload</li>
 * </ol>
 */
public final class JuniwardAlgorithm implements StegoAlgorithm {

    /**
     * Compute the F5 LSB of a DCT coefficient.
     *
     * @param c the coefficient value
     * @return 0 or 1 for the LSB, or -1 if the coefficient is zero
     */
    private static int f5lsb(int c) {
        if (c > 0) return c & 1;
        if (c < 0) return 1 - ((-c) & 1);
        return -1; // zero coefficient
    }

    /**
     * Apply a flip to a coefficient for STC embedding.
     * For |c| == 1, moves away from zero (to avoid creating zeros).
     * For |c| > 1, moves toward zero.
     *
     * @param coeff the coefficient array
     * @param idx   the index of the coefficient to flip
     */
    private static void applyFlip(int[] coeff, int idx) {
        int c = coeff[idx];
        if (c == 1) { coeff[idx] = 2; return; }
        if (c == -1) { coeff[idx] = -2; return; }
        if (c > 0) { coeff[idx] = c - 1; return; }
        if (c < 0) { coeff[idx] = c + 1; }
    }

    /**
     * Compute the STC flip cost for a coefficient given its J-UNIWARD cost.
     * The flip cost represents the distortion incurred by changing this
     * coefficient's LSB.
     *
     * @param c       the coefficient value
     * @param costVal the J-UNIWARD cost at this position
     * @return the flip cost for STC embedding
     */
    private static double stcFlipCost(int c, double costVal) {
        // The cost of flipping is the J-UNIWARD distortion cost.
        // For coefficients with magnitude 1, flipping moves away from zero
        // (to 2 or -2), so the cost is the same positional cost.
        return costVal;
    }

    @Override
    public void embed(int[] coeff, int coeffCount, byte[] data, byte[] key,
                      EmbedContext context) throws Exception {

        // Step 1: Compute J-UNIWARD cost map
        double[] costs = JuniwardCostMap.computeCosts(
                coeffCount, context.spatialY, context.yWidth, context.yHeight,
                context.quantTable);

        // Step 2: Build embeddable coefficient list using F5 permutation
        F5Random random = new F5Random(key);
        F5Permutation perm = new F5Permutation(coeffCount, random);

        // First pass: count embeddable coefficients to pre-allocate
        int embeddableCount = 0;
        for (int i = 0; i < coeffCount; i++) {
            int si = perm.getShuffled(i);
            if (si % 64 == 0) continue;   // skip DC
            if (coeff[si] == 0) continue;  // skip zeros
            int lsb = f5lsb(coeff[si]);
            if (lsb < 0) continue;
            embeddableCount++;
        }

        int[] embeddableIdx = new int[embeddableCount];
        int[] embeddableLsbs = new int[embeddableCount];
        double[] embeddableCosts = new double[embeddableCount];

        int ei = 0;
        for (int i = 0; i < coeffCount; i++) {
            int si = perm.getShuffled(i);
            if (si % 64 == 0) continue;   // skip DC
            if (coeff[si] == 0) continue;  // skip zeros
            int lsb = f5lsb(coeff[si]);
            if (lsb < 0) continue;
            embeddableIdx[ei] = si;
            embeddableLsbs[ei] = lsb;
            embeddableCosts[ei] = stcFlipCost(coeff[si], costs[si]);
            ei++;
        }

        int n = embeddableCount;
        if (n < 32)
            throw new IllegalArgumentException("Image has insufficient capacity for steganographic header (need 32 embeddable coefficients, have " + n + ")");
        int dataLen = Math.min(data.length, 0x7FFFFF);

        // Step 3: Embed 32-bit header via simple LSB overwrite
        int headerLen = 32;
        int headerVal = dataLen & 0x7FFFFF;
        headerVal ^= random.getNextByte() & 0xFF;
        headerVal ^= (random.getNextByte() & 0xFF) << 8;
        headerVal ^= (random.getNextByte() & 0xFF) << 16;
        headerVal ^= (random.getNextByte() & 0xFF) << 24;

        for (int i = 0; i < headerLen && i < 32; i++) {
            int targetBit = (headerVal >> i) & 1;
            if (embeddableLsbs[i] != targetBit) {
                applyFlip(coeff, embeddableIdx[i]);
                embeddableLsbs[i] = targetBit;
            }
        }

        // Step 4: Generate STC sub-columns from PRNG (bit 0 always set)
        int[] subCols = new int[n];
        for (int i = 0; i < n; i++) {
            subCols[i] = (random.getNextByte() & (StcEmbed.STC_NUM_STATES - 1)) | 1;
        }

        // Step 5: STC embed
        byte[] payload = data;
        if (dataLen < data.length) {
            payload = new byte[dataLen];
            System.arraycopy(data, 0, payload, 0, dataLen);
        }
        int[] flips = StcEmbed.embed(embeddableLsbs, embeddableCosts, payload,
                subCols, headerLen);

        // Step 6: Apply flips to the actual coefficients
        for (int flipIdx : flips) {
            applyFlip(coeff, embeddableIdx[flipIdx]);
        }
    }

    @Override
    public byte[] extract(int[] coefficients, int coeffCount, byte[] key)
            throws Exception {

        F5Random random = new F5Random(key);
        F5Permutation perm = new F5Permutation(coeffCount, random);

        // Collect embeddable LSBs (coefficients are in zigzag order from reader,
        // so apply DE_ZIGZAG remapping just like F5Extract does)
        // First pass: count
        int embeddableCount = 0;
        for (int i = 0; i < coeffCount; i++) {
            int si = perm.getShuffled(i);
            int blockBase = si - (si % 64);
            int remapped = blockBase + JpegConstants.DE_ZIGZAG[si % 64];
            if (remapped % 64 == 0) continue;  // skip DC after remapping
            if (coefficients[remapped] == 0) continue;
            int lsb = f5lsb(coefficients[remapped]);
            if (lsb < 0) continue;
            embeddableCount++;
        }

        int[] embeddableLsbs = new int[embeddableCount];
        int ei = 0;
        // Reset PRNG and permutation to re-collect in same order
        F5Random random2 = new F5Random(key);
        F5Permutation perm2 = new F5Permutation(coeffCount, random2);

        for (int i = 0; i < coeffCount; i++) {
            int si = perm2.getShuffled(i);
            int blockBase = si - (si % 64);
            int remapped = blockBase + JpegConstants.DE_ZIGZAG[si % 64];
            if (remapped % 64 == 0) continue;
            if (coefficients[remapped] == 0) continue;
            int lsb = f5lsb(coefficients[remapped]);
            if (lsb < 0) continue;
            embeddableLsbs[ei++] = lsb;
        }

        int n = embeddableCount;

        // Extract 32-bit header
        int headerVal = 0;
        for (int i = 0; i < 32 && i < n; i++) {
            headerVal |= (embeddableLsbs[i] << i);
        }
        // The embed PRNG state was: after permutation, after 4 header XOR bytes.
        // We used random2 for the permutation. Now XOR with the same PRNG bytes.
        headerVal ^= random2.getNextByte() & 0xFF;
        headerVal ^= (random2.getNextByte() & 0xFF) << 8;
        headerVal ^= (random2.getNextByte() & 0xFF) << 16;
        headerVal ^= (random2.getNextByte() & 0xFF) << 24;

        int dataLen = headerVal & 0x7FFFFF;
        if (dataLen <= 0 || dataLen > 0x7FFFFF) {
            throw new Exception("J-UNIWARD: invalid data length " + dataLen
                    + " (wrong key or no hidden data)");
        }

        // Generate STC sub-columns from PRNG (same sequence as embedding, bit 0 always set)
        int[] subCols = new int[n];
        for (int i = 0; i < n; i++) {
            subCols[i] = (random2.getNextByte() & (StcEmbed.STC_NUM_STATES - 1)) | 1;
        }

        // STC extract
        int headerLen = Math.min(32, n);
        int msgBits = dataLen * 8;
        byte[] msgBytes = StcExtract.extract(embeddableLsbs, subCols,
                headerLen, msgBits);

        // Return only the requested number of bytes
        if (msgBytes.length > dataLen) {
            byte[] result = new byte[dataLen];
            System.arraycopy(msgBytes, 0, result, 0, dataLen);
            return result;
        }
        return msgBytes;
    }
}
