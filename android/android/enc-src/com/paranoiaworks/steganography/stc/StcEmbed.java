package com.paranoiaworks.steganography.stc;

import java.util.ArrayList;

/**
 * Syndrome-Trellis Code (STC) embedding.
 *
 * <p>Performs minimum-cost embedding of a message into cover LSBs using
 * a Viterbi-like dynamic programming algorithm over a trellis defined
 * by the sub-matrix columns. The method returns the set of cover
 * element indices that should be flipped to embed the message.</p>
 */
public final class StcEmbed {

    /** Constraint height of the STC sub-matrix. */
    public static final int STC_H = 7;

    /** Number of trellis states (2^STC_H). */
    public static final int STC_NUM_STATES = 128;

    private StcEmbed() {
        // utility class
    }

    /**
     * Embeds a message into cover LSBs using syndrome-trellis codes.
     *
     * @param coverLsbs  LSB values of the cover elements (0 or 1)
     * @param flipCosts  distortion cost for flipping each cover element
     * @param message    message bytes to embed (bits read LSB-first per byte)
     * @param subCols    sub-matrix column values for each cover element
     * @param headerLen  number of leading cover elements to skip (header)
     * @return array of cover element indices that should be flipped
     * @throws RuntimeException if capacity is insufficient or no valid
     *                          trellis state is found
     */
    public static int[] embed(int[] coverLsbs, double[] flipCosts,
                              byte[] message, int[] subCols, int headerLen) {

        final int n = coverLsbs.length - headerLen;
        final int msgBits = message.length * 8;
        if (msgBits == 0 || n == 0) return new int[0];

        final int numStates = STC_NUM_STATES;
        final int mask = numStates - 1;
        final int w = n / msgBits;
        if (w < 2) {
            throw new RuntimeException(
                    "J-UNIWARD: insufficient capacity for STC");
        }

        final ArrayList<Integer> flipsToApply = new ArrayList<>();
        int state = 0;

        for (int k = 0; k < msgBits; k++) {
            final int msgBit = (message[k >> 3] >> (k & 7)) & 1;
            final int blockStart = headerLen + k * w;
            final int blockEnd = (k == msgBits - 1)
                    ? coverLsbs.length
                    : headerLen + (k + 1) * w;
            final int blockLen = blockEnd - blockStart;

            final int dpSize = numStates * (blockLen + 1);
            final float[] dpCost = new float[dpSize];
            for (int i = 0; i < dpSize; i++) {
                dpCost[i] = Float.POSITIVE_INFINITY;
            }
            dpCost[state] = 0;

            final short[] dpParent = new short[dpSize];
            final byte[] dpChoice = new byte[dpSize];

            for (int j = 0; j < blockLen; j++) {
                final int idx = blockStart + j;
                final int col = subCols[idx] & mask;
                final int cLsb = coverLsbs[idx];
                final float fCost = (float) flipCosts[idx];
                final int base = j * numStates;
                final int nextBase = (j + 1) * numStates;

                for (int s = 0; s < numStates; s++) {
                    final float curCost = dpCost[base + s];
                    if (curCost == Float.POSITIVE_INFINITY) continue;

                    // Option 0: keep (don't flip)
                    final int ns0 = (cLsb != 0) ? (s ^ col) : s;
                    if (curCost < dpCost[nextBase + ns0]) {
                        dpCost[nextBase + ns0] = curCost;
                        dpParent[nextBase + ns0] = (short) s;
                        dpChoice[nextBase + ns0] = 0;
                    }

                    // Option 1: flip
                    final int flippedLsb = 1 - cLsb;
                    final int ns1 = (flippedLsb != 0) ? (s ^ col) : s;
                    final float newCost = curCost + fCost;
                    if (newCost < dpCost[nextBase + ns1]) {
                        dpCost[nextBase + ns1] = newCost;
                        dpParent[nextBase + ns1] = (short) s;
                        dpChoice[nextBase + ns1] = 1;
                    }
                }
            }

            float bestCost = Float.POSITIVE_INFINITY;
            int bestState = -1;
            final int endBase = blockLen * numStates;
            for (int s = 0; s < numStates; s++) {
                if ((s & 1) != msgBit) continue;
                if (dpCost[endBase + s] < bestCost) {
                    bestCost = dpCost[endBase + s];
                    bestState = s;
                }
            }

            if (bestState == -1) {
                throw new RuntimeException("STC: no valid state found");
            }

            int traceState = bestState;
            for (int j = blockLen; j > 0; j--) {
                final byte choice = dpChoice[j * numStates + traceState];
                if (choice == 1) {
                    flipsToApply.add(blockStart + j - 1);
                }
                traceState = dpParent[j * numStates + traceState];
            }

            state = bestState >> 1;
        }

        final int[] result = new int[flipsToApply.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = flipsToApply.get(i);
        }
        return result;
    }
}
