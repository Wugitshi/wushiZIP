/*
 * F5 Steganography
 * SPDX-License-Identifier: MIT
 *
 * JPEG marker and table constants.
 * Values are from the public ITU-T T.81 / ISO 10918-1 specification.
 */
package com.paranoiaworks.steganography.jpeg;

/** JPEG marker bytes and standard tables from ITU-T T.81. */
public final class JpegConstants {

    private JpegConstants() {}

    // JPEG markers (second byte after 0xFF)
    public static final int SOI  = 0xD8;
    public static final int EOI  = 0xD9;
    public static final int SOS  = 0xDA;
    public static final int SOF0 = 0xC0; // Baseline DCT
    public static final int DHT  = 0xC4;
    public static final int DQT  = 0xDB;
    public static final int DRI  = 0xDD;
    public static final int COM  = 0xFE;
    // APP markers 0xE0-0xEF
    public static final int APP0 = 0xE0;

    /**
     * Zigzag scan order: maps zigzag position to raster position.
     * jpegNaturalOrder[zigzag_index] = raster_index
     */
    public static final int[] ZIGZAG_ORDER = {
         0,  1,  8, 16,  9,  2,  3, 10,
        17, 24, 32, 25, 18, 11,  4,  5,
        12, 19, 26, 33, 40, 48, 41, 34,
        27, 20, 13,  6,  7, 14, 21, 28,
        35, 42, 49, 56, 57, 50, 43, 36,
        29, 22, 15, 23, 30, 37, 44, 51,
        58, 59, 52, 45, 38, 31, 39, 46,
        53, 60, 61, 54, 47, 55, 62, 63
    };

    /**
     * DeZigZag for extraction: maps raster position to zigzag position.
     * Used in the original F5 extraction path.
     */
    public static final int[] DE_ZIGZAG = {
         0,  1,  5,  6, 14, 15, 27, 28,
         2,  4,  7, 13, 16, 26, 29, 42,
         3,  8, 12, 17, 25, 30, 41, 43,
         9, 11, 18, 24, 31, 40, 44, 53,
        10, 19, 23, 32, 39, 45, 52, 54,
        20, 22, 33, 38, 46, 51, 55, 60,
        21, 34, 37, 47, 50, 56, 59, 61,
        35, 36, 48, 49, 57, 58, 62, 63
    };

    /** Standard IJG luminance quantization table (row-major, pre-scaling). */
    public static final int[] STD_LUMINANCE_QUANT = {
        16, 11, 10, 16,  24,  40,  51,  61,
        12, 12, 14, 19,  26,  58,  60,  55,
        14, 13, 16, 24,  40,  57,  69,  56,
        14, 17, 22, 29,  51,  87,  80,  62,
        18, 22, 37, 56,  68, 109, 103,  77,
        24, 35, 55, 64,  81, 104, 113,  92,
        49, 64, 78, 87, 103, 121, 120, 101,
        72, 92, 95, 98, 112, 100, 103,  99
    };

    /** Standard IJG chrominance quantization table (row-major, pre-scaling). */
    public static final int[] STD_CHROMINANCE_QUANT = {
        17, 18, 24, 47, 99, 99, 99, 99,
        18, 21, 26, 66, 99, 99, 99, 99,
        24, 26, 56, 99, 99, 99, 99, 99,
        47, 66, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99
    };

    /**
     * Compute IJG quality-scaled quantization table.
     * @param baseTable STD_LUMINANCE_QUANT or STD_CHROMINANCE_QUANT
     * @param quality 1-100
     * @return 64-element scaled quantization table
     */
    public static int[] scaleQuantTable(int[] baseTable, int quality) {
        if (quality <= 0) quality = 1;
        if (quality > 100) quality = 100;
        int scale = quality < 50 ? 5000 / quality : 200 - quality * 2;
        int[] result = new int[64];
        for (int i = 0; i < 64; i++) {
            int val = (baseTable[i] * scale + 50) / 100;
            if (val <= 0) val = 1;
            if (val > 255) val = 255;
            result[i] = val;
        }
        return result;
    }
}
