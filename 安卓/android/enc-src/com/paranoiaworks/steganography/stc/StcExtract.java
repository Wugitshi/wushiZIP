package com.paranoiaworks.steganography.stc;

/**
 * Syndrome-Trellis Code (STC) extraction.
 *
 * <p>Recovers the embedded message from stego LSBs by computing block
 * syndromes over the sub-matrix columns. This is the inverse of the
 * embedding performed by {@link StcEmbed}.</p>
 */
public final class StcExtract {

    private StcExtract() {
        // utility class
    }

    /**
     * Extracts a message from stego LSBs using syndrome-trellis codes.
     *
     * @param stegoLsbs    LSB values of the stego elements (0 or 1)
     * @param subCols      sub-matrix column values for each stego element
     * @param headerLen    number of leading stego elements to skip (header)
     * @param msgBitCount  total number of message bits to extract
     * @return the extracted message as a byte array
     */
    public static byte[] extract(int[] stegoLsbs, int[] subCols,
                                 int headerLen, int msgBitCount) {

        final int n = stegoLsbs.length - headerLen;
        final int mask = StcEmbed.STC_NUM_STATES - 1;
        final int w = n / msgBitCount;
        final byte[] msgBytes = new byte[(msgBitCount + 7) / 8];
        int state = 0;

        for (int k = 0; k < msgBitCount; k++) {
            final int blockStart = headerLen + k * w;
            final int blockEnd = (k == msgBitCount - 1)
                    ? stegoLsbs.length
                    : headerLen + (k + 1) * w;

            int blockSyndrome = 0;
            for (int j = blockStart; j < blockEnd; j++) {
                if (stegoLsbs[j] == 1) {
                    blockSyndrome ^= (subCols[j] & mask);
                }
            }

            final int full = state ^ blockSyndrome;
            final int msgBit = full & 1;
            state = full >> 1;

            if (msgBit != 0) {
                msgBytes[k >> 3] |= (byte) (1 << (k & 7));
            }
        }

        return msgBytes;
    }
}
