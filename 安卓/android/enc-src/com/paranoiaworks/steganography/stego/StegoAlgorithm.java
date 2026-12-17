package com.paranoiaworks.steganography.stego;

/**
 * Interface for steganographic embedding/extraction algorithms.
 */
public interface StegoAlgorithm {
    /**
     * Embed data into DCT coefficients (in-place modification).
     * Called during JPEG encoding, after DCT+quantization but before Huffman coding.
     *
     * @param coeff flat coefficient array in raster order (modified in-place)
     * @param coeffCount number of valid coefficients
     * @param data encrypted payload bytes to embed
     * @param key steganographic key bytes
     * @param context additional context (spatial luminance, quant table, etc.)
     */
    void embed(int[] coeff, int coeffCount, byte[] data, byte[] key, EmbedContext context) throws Exception;

    /**
     * Extract data from DCT coefficients.
     * Called after JPEG decoding.
     *
     * @param coefficients flat coefficient array in zigzag order (from JpegCoeffReader)
     * @param coeffCount number of valid coefficients
     * @param key steganographic key bytes
     * @return extracted encrypted payload bytes
     */
    byte[] extract(int[] coefficients, int coeffCount, byte[] key) throws Exception;
}
