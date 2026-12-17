/*
 * JPEG Encoder - Based on James R. Weeks' encoder (1998, BSD-2-Clause).
 * Restructured and cleaned up for the F5 steganography project.
 * SPDX-License-Identifier: BSD-2-Clause AND MIT
 *
 * The DCT and Huffman encoding algorithms are from the IJG JPEG-6a library.
 * Quantization tables and Huffman tables are standard IJG tables.
 */
package com.paranoiaworks.steganography.jpeg;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * JPEG baseline encoder with coefficient-level access for F5 steganography.
 * Encodes RGB pixels to JPEG using 4:2:0 chroma subsampling and standard
 * IJG quantization/Huffman tables.
 */
public final class JpegEncoder {

    private final int width, height;
    private final int quality;
    private final int[][] quantTables = new int[2][64];      // [luma, chroma][64]
    private final double[][] divisors = new double[2][64];    // AAN scale factors

    // Component layout for 4:2:0: Y has Hsamp=2,Vsamp=2; Cb,Cr have 1,1
    private static final int NUM_COMPONENTS = 3;
    private static final int[] HSAMP = {2, 1, 1};
    private static final int[] VSAMP = {2, 1, 1};
    private static final int[] QTABLE_NUM = {0, 1, 1};
    private static final int[] DC_TABLE_NUM = {0, 1, 1};
    private static final int[] AC_TABLE_NUM = {0, 1, 1};
    private static final int[] COMP_ID = {1, 2, 3};

    // Block dimensions per component
    private final int[] compWidth = new int[3];
    private final int[] compHeight = new int[3];
    private final int[] blockWidth = new int[3];
    private final int[] blockHeight = new int[3];
    private int minBlockWidth, minBlockHeight;

    public JpegEncoder(int width, int height, int quality) {
        this.width = width;
        this.height = height;
        this.quality = quality;
        initQuantTables(quality);
        computeBlockDimensions();
    }

    /**
     * Encode pixels to JPEG, optionally embedding F5 data.
     * @param pixels   ARGB pixel array (width * height)
     * @param out      output stream for JPEG data
     * @param embedder optional callback to modify coefficients before Huffman encoding
     */
    public void encode(int[] pixels, OutputStream out, CoeffModifier embedder) throws Exception {
        BufferedOutputStream bos = new BufferedOutputStream(out);

        // Step 1: RGB -> YCbCr with 4:2:0 subsampling
        float[][] Y = new float[compHeight[0]][compWidth[0]];
        float[][] Cb = new float[compHeight[1]][compWidth[1]];
        float[][] Cr = new float[compHeight[2]][compWidth[2]];
        rgbToYcc(pixels, Y, Cb, Cr);

        float[][][] components = {Y, Cb, Cr};

        // Step 2: Forward DCT + Quantize -> flat coefficient array
        int coeffCount = countCoefficients();
        int[] coeff = new int[coeffCount];
        forwardDctAndQuantize(components, coeff);

        // Free component arrays
        components = null; Y = null; Cb = null; Cr = null;

        // Step 3: Optional F5 embedding (modifies coeff in place)
        if (embedder != null) {
            embedder.modify(coeff, coeffCount);
        }

        // Step 4: Write JPEG headers
        writeHeaders(bos);

        // Step 5: Huffman encode coefficients
        huffmanEncode(bos, coeff, coeffCount);

        // Step 6: Write EOI
        bos.write(0xFF);
        bos.write(0xD9);
        bos.flush();
    }

    /** Callback interface for coefficient modification (F5 embedding). */
    public interface CoeffModifier {
        void modify(int[] coeff, int coeffCount) throws Exception;
    }

    /**
     * Extended callback interface that also receives spatial Y and quant table context.
     * Used by content-adaptive algorithms like J-UNIWARD.
     */
    public interface CoeffModifierEx {
        void modify(int[] coeff, int coeffCount, double[] spatialY,
                    int yWidth, int yHeight, int[] quantTable) throws Exception;
    }

    /**
     * Encode pixels to JPEG with extended embedding context.
     * Passes spatial luminance and quantization table to the embedder.
     */
    public void encode(int[] pixels, OutputStream out, CoeffModifierEx embedder) throws Exception {
        BufferedOutputStream bos = new BufferedOutputStream(out);

        // Step 1: RGB -> YCbCr with 4:2:0 subsampling
        float[][] Y = new float[compHeight[0]][compWidth[0]];
        float[][] Cb = new float[compHeight[1]][compWidth[1]];
        float[][] Cr = new float[compHeight[2]][compWidth[2]];
        rgbToYcc(pixels, Y, Cb, Cr);

        // Extract spatial Y as double[] for J-UNIWARD cost map
        int yW = compWidth[0], yH = compHeight[0];
        double[] spatialY = new double[yW * yH];
        for (int r = 0; r < yH; r++)
            for (int c = 0; c < yW; c++)
                spatialY[r * yW + c] = Y[r][c];

        float[][][] components = {Y, Cb, Cr};

        // Step 2: Forward DCT + Quantize -> flat coefficient array
        int coeffCount = countCoefficients();
        int[] coeff = new int[coeffCount];
        forwardDctAndQuantize(components, coeff);

        // Free component arrays
        components = null; Y = null; Cb = null; Cr = null;

        // Step 3: Extended embedding with spatial context
        if (embedder != null) {
            embedder.modify(coeff, coeffCount, spatialY, yW, yH,
                    quantTables[0].clone());
        }

        // Step 4: Write JPEG headers
        writeHeaders(bos);

        // Step 5: Huffman encode coefficients
        huffmanEncode(bos, coeff, coeffCount);

        // Step 6: Write EOI
        bos.write(0xFF);
        bos.write(0xD9);
        bos.flush();
    }

    // =======================================================================
    // Quantization table initialization (IJG quality scaling)
    // =======================================================================

    private void initQuantTables(int q) {
        double[] aanScale = {1.0, 1.387039845, 1.306562965, 1.175875602,
                             1.0, 0.785694958, 0.541196100, 0.275899379};
        int scaleFactor;
        if (q <= 0) scaleFactor = 5000;
        else if (q < 50) scaleFactor = 5000 / q;
        else if (q < 100) scaleFactor = 200 - q * 2;
        else scaleFactor = 1;

        for (int i = 0; i < 64; i++) {
            int tl = (JpegConstants.STD_LUMINANCE_QUANT[i] * scaleFactor + 50) / 100;
            if (tl < 1) tl = 1; if (tl > 255) tl = 255;
            quantTables[0][i] = tl;

            int tc = (JpegConstants.STD_CHROMINANCE_QUANT[i] * scaleFactor + 50) / 100;
            if (tc < 1) tc = 1; if (tc > 255) tc = 255;
            quantTables[1][i] = tc;
        }

        for (int table = 0; table < 2; table++) {
            int idx = 0;
            for (int row = 0; row < 8; row++) {
                for (int col = 0; col < 8; col++) {
                    divisors[table][idx] = 1.0 / (quantTables[table][idx]
                            * aanScale[row] * aanScale[col] * 8.0);
                    idx++;
                }
            }
        }
    }

    // =======================================================================
    // Block dimension computation
    // =======================================================================

    private void computeBlockDimensions() {
        int maxH = 1, maxV = 1;
        for (int c = 0; c < NUM_COMPONENTS; c++) {
            maxH = Math.max(maxH, HSAMP[c]);
            maxV = Math.max(maxV, VSAMP[c]);
        }
        for (int c = 0; c < NUM_COMPONENTS; c++) {
            int w = ((width % 8 != 0) ? ((int) Math.ceil(width / 8.0)) * 8 : width);
            compWidth[c] = (w / maxH) * HSAMP[c];
            blockWidth[c] = (int) Math.ceil(compWidth[c] / 8.0);

            int h = ((height % 8 != 0) ? ((int) Math.ceil(height / 8.0)) * 8 : height);
            compHeight[c] = (h / maxV) * VSAMP[c];
            blockHeight[c] = (int) Math.ceil(compHeight[c] / 8.0);
        }
        minBlockWidth = blockWidth[0];
        minBlockHeight = blockHeight[0];
        for (int c = 1; c < NUM_COMPONENTS; c++) {
            minBlockWidth = Math.min(minBlockWidth, blockWidth[c]);
            minBlockHeight = Math.min(minBlockHeight, blockHeight[c]);
        }
    }

    private int countCoefficients() {
        int count = 0;
        for (int r = 0; r < minBlockHeight; r++)
            for (int c = 0; c < minBlockWidth; c++)
                for (int comp = 0; comp < NUM_COMPONENTS; comp++)
                    count += VSAMP[comp] * HSAMP[comp] * 64;
        return count;
    }

    // =======================================================================
    // RGB -> YCbCr + 4:2:0 downsampling
    // =======================================================================

    private void rgbToYcc(int[] pixels, float[][] Y, float[][] Cb1, float[][] Cr1) {
        // First pass: full-resolution YCbCr
        float[][] CbFull = new float[compHeight[0]][compWidth[0]];
        float[][] CrFull = new float[compHeight[0]][compWidth[0]];

        int idx = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int r = (pixels[idx] >> 16) & 0xFF;
                int g = (pixels[idx] >> 8) & 0xFF;
                int b = pixels[idx] & 0xFF;
                Y[y][x]      = (float) (0.299 * r + 0.587 * g + 0.114 * b);
                CbFull[y][x] = 128 + (float) (-0.16874 * r - 0.33126 * g + 0.5 * b);
                CrFull[y][x] = 128 + (float) (0.5 * r - 0.41869 * g - 0.08131 * b);
                idx++;
            }
            // Replicate last column to padded width
            for (int x = width; x < compWidth[0]; x++) {
                Y[y][x]      = Y[y][width - 1];
                CbFull[y][x] = CbFull[y][width - 1];
                CrFull[y][x] = CrFull[y][width - 1];
            }
        }
        // Replicate last row to padded height
        for (int y = height; y < compHeight[0]; y++) {
            System.arraycopy(Y[height - 1], 0, Y[y], 0, compWidth[0]);
            System.arraycopy(CbFull[height - 1], 0, CbFull[y], 0, compWidth[0]);
            System.arraycopy(CrFull[height - 1], 0, CrFull[y], 0, compWidth[0]);
        }

        // Downsample Cb and Cr (box filter, 2x2 -> 1)
        downsample(CbFull, Cb1, 1);
        downsample(CrFull, Cr1, 2);
    }

    private void downsample(float[][] src, float[][] dst, int comp) {
        int inrow = 0, incol;
        for (int outrow = 0; outrow < compHeight[comp]; outrow++) {
            int bias = 1;
            incol = 0;
            for (int outcol = 0; outcol < compWidth[comp]; outcol++) {
                float temp = src[inrow][incol];
                temp += src[inrow][incol + 1];
                temp += src[inrow + 1][incol];
                temp += src[inrow + 1][incol + 1] + bias;
                dst[outrow][outcol] = temp / 4.0f;
                bias ^= 3;
                incol += 2;
            }
            inrow += 2;
        }
    }

    // =======================================================================
    // Forward DCT (AAN method from IJG) + Quantization
    // =======================================================================

    private void forwardDctAndQuantize(float[][][] components, int[] coeff) {
        double[][] dctBuf = new double[8][8];
        int coeffIdx = 0;

        for (int r = 0; r < minBlockHeight; r++) {
            for (int c = 0; c < minBlockWidth; c++) {
                int xpos = c * 8;
                int ypos = r * 8;
                for (int comp = 0; comp < NUM_COMPONENTS; comp++) {
                    float[][] compData = components[comp];
                    for (int vi = 0; vi < VSAMP[comp]; vi++) {
                        for (int hi = 0; hi < HSAMP[comp]; hi++) {
                            int xoff = hi * 8;
                            int yoff = vi * 8;

                            // Load 8x8 block (with boundary clamping)
                            for (int a = 0; a < 8; a++) {
                                for (int b = 0; b < 8; b++) {
                                    int ia = ypos * VSAMP[comp] + yoff + a;
                                    int ib = xpos * HSAMP[comp] + xoff + b;
                                    // Clamp to component bounds (Westfeld's fix)
                                    if (ia >= compHeight[comp]) ia = compHeight[comp] - 1;
                                    if (ib >= compWidth[comp]) ib = compWidth[comp] - 1;
                                    dctBuf[a][b] = compData[ia][ib] - 128.0;
                                }
                            }

                            // Forward DCT (AAN)
                            forwardDctAan(dctBuf);

                            // Quantize
                            int qt = QTABLE_NUM[comp];
                            int idx = 0;
                            for (int a = 0; a < 8; a++) {
                                for (int b = 0; b < 8; b++) {
                                    coeff[coeffIdx + idx] = (int) Math.round(
                                            dctBuf[a][b] * divisors[qt][idx]);
                                    idx++;
                                }
                            }
                            coeffIdx += 64;
                        }
                    }
                }
            }
        }
    }

    /** AAN forward DCT, operates in-place on 8x8 block. */
    private static void forwardDctAan(double[][] d) {
        // Rows
        for (int i = 0; i < 8; i++) {
            double t0 = d[i][0] + d[i][7], t7 = d[i][0] - d[i][7];
            double t1 = d[i][1] + d[i][6], t6 = d[i][1] - d[i][6];
            double t2 = d[i][2] + d[i][5], t5 = d[i][2] - d[i][5];
            double t3 = d[i][3] + d[i][4], t4 = d[i][3] - d[i][4];

            double t10 = t0 + t3, t13 = t0 - t3;
            double t11 = t1 + t2, t12 = t1 - t2;

            d[i][0] = t10 + t11;
            d[i][4] = t10 - t11;
            double z1 = (t12 + t13) * 0.707106781;
            d[i][2] = t13 + z1;
            d[i][6] = t13 - z1;

            t10 = t4 + t5; t11 = t5 + t6; t12 = t6 + t7;
            double z5 = (t10 - t12) * 0.382683433;
            double z2 = 0.541196100 * t10 + z5;
            double z4 = 1.306562965 * t12 + z5;
            double z3 = t11 * 0.707106781;
            double z11 = t7 + z3, z13 = t7 - z3;

            d[i][5] = z13 + z2; d[i][3] = z13 - z2;
            d[i][1] = z11 + z4; d[i][7] = z11 - z4;
        }
        // Columns
        for (int i = 0; i < 8; i++) {
            double t0 = d[0][i] + d[7][i], t7 = d[0][i] - d[7][i];
            double t1 = d[1][i] + d[6][i], t6 = d[1][i] - d[6][i];
            double t2 = d[2][i] + d[5][i], t5 = d[2][i] - d[5][i];
            double t3 = d[3][i] + d[4][i], t4 = d[3][i] - d[4][i];

            double t10 = t0 + t3, t13 = t0 - t3;
            double t11 = t1 + t2, t12 = t1 - t2;

            d[0][i] = t10 + t11;
            d[4][i] = t10 - t11;
            double z1 = (t12 + t13) * 0.707106781;
            d[2][i] = t13 + z1;
            d[6][i] = t13 - z1;

            t10 = t4 + t5; t11 = t5 + t6; t12 = t6 + t7;
            double z5 = (t10 - t12) * 0.382683433;
            double z2 = 0.541196100 * t10 + z5;
            double z4 = 1.306562965 * t12 + z5;
            double z3 = t11 * 0.707106781;
            double z11 = t7 + z3, z13 = t7 - z3;

            d[5][i] = z13 + z2; d[3][i] = z13 - z2;
            d[1][i] = z11 + z4; d[7][i] = z11 - z4;
        }
    }

    // =======================================================================
    // Huffman Encoding (standard IJG tables)
    // =======================================================================

    private int hufBits, hufBuf; // bit buffer state

    private void huffmanEncode(BufferedOutputStream out, int[] coeff, int coeffCount)
            throws IOException {
        int[][] dcMatrixLuma = buildHuffTable(STD_BITS_DC_LUMA, STD_VALS_DC_LUMA, 12);
        int[][] dcMatrixChroma = buildHuffTable(STD_BITS_DC_CHROMA, STD_VALS_DC_CHROMA, 12);
        int[][] acMatrixLuma = buildHuffTable(STD_BITS_AC_LUMA, STD_VALS_AC_LUMA, 255);
        int[][] acMatrixChroma = buildHuffTable(STD_BITS_AC_CHROMA, STD_VALS_AC_CHROMA, 255);

        int[][][] dcMatrix = {dcMatrixLuma, dcMatrixChroma};
        int[][][] acMatrix = {acMatrixLuma, acMatrixChroma};

        int[] lastDC = new int[NUM_COMPONENTS];
        int ci = 0;
        int[] block = new int[64];

        hufBits = 0;
        hufBuf = 0;

        for (int r = 0; r < minBlockHeight; r++) {
            for (int c = 0; c < minBlockWidth; c++) {
                for (int comp = 0; comp < NUM_COMPONENTS; comp++) {
                    for (int vi = 0; vi < VSAMP[comp]; vi++) {
                        for (int hi = 0; hi < HSAMP[comp]; hi++) {
                            System.arraycopy(coeff, ci, block, 0, 64);
                            encodeBlock(out, block, lastDC[comp],
                                    dcMatrix[DC_TABLE_NUM[comp]],
                                    acMatrix[AC_TABLE_NUM[comp]]);
                            lastDC[comp] = block[0];
                            ci += 64;
                        }
                    }
                }
            }
        }

        flushBitBuffer(out);
    }

    private void encodeBlock(BufferedOutputStream out, int[] block, int lastDC,
                             int[][] dcTable, int[][] acTable) throws IOException {
        // DC coefficient (differential)
        int temp = block[0] - lastDC;
        int temp2 = temp;
        if (temp < 0) { temp = -temp; temp2--; }
        int nbits = 0;
        while (temp != 0) { nbits++; temp >>= 1; }
        writeBits(out, dcTable[nbits][0], dcTable[nbits][1]);
        if (nbits != 0) writeBits(out, temp2, nbits);

        // AC coefficients (zigzag order)
        int runlen = 0;
        for (int k = 1; k < 64; k++) {
            temp = block[JpegConstants.ZIGZAG_ORDER[k]];
            if (temp == 0) {
                runlen++;
            } else {
                while (runlen > 15) {
                    writeBits(out, acTable[0xF0][0], acTable[0xF0][1]);
                    runlen -= 16;
                }
                temp2 = temp;
                if (temp < 0) { temp = -temp; temp2--; }
                nbits = 1;
                while ((temp >>= 1) != 0) nbits++;
                int sym = (runlen << 4) + nbits;
                writeBits(out, acTable[sym][0], acTable[sym][1]);
                writeBits(out, temp2, nbits);
                runlen = 0;
            }
        }
        if (runlen > 0) {
            writeBits(out, acTable[0][0], acTable[0][1]); // EOB
        }
    }

    private void writeBits(BufferedOutputStream out, int code, int size) throws IOException {
        int buf = code & ((1 << size) - 1);
        int bits = hufBits + size;
        buf <<= 24 - bits;
        buf |= hufBuf;

        while (bits >= 8) {
            int c = (buf >> 16) & 0xFF;
            out.write(c);
            if (c == 0xFF) out.write(0); // byte stuffing
            buf <<= 8;
            bits -= 8;
        }
        hufBuf = buf;
        hufBits = bits;
    }

    private void flushBitBuffer(BufferedOutputStream out) throws IOException {
        while (hufBits >= 8) {
            int c = (hufBuf >> 16) & 0xFF;
            out.write(c);
            if (c == 0xFF) out.write(0);
            hufBuf <<= 8;
            hufBits -= 8;
        }
        if (hufBits > 0) {
            int c = (hufBuf >> 16) & 0xFF;
            out.write(c);
        }
    }

    // =======================================================================
    // Huffman table construction (IJG Annex C)
    // =======================================================================

    private static int[][] buildHuffTable(int[] bits, int[] vals, int maxSym) {
        int[][] table = new int[maxSym][2]; // [symbol][code, size]
        int[] huffsize = new int[257];
        int[] huffcode = new int[257];

        int p = 0;
        for (int l = 1; l <= 16; l++)
            for (int i = 1; i <= bits[l]; i++)
                huffsize[p++] = l;
        huffsize[p] = 0;
        int lastp = p;

        int code = 0, si = huffsize[0];
        p = 0;
        while (huffsize[p] != 0) {
            while (huffsize[p] == si) huffcode[p++] = code++;
            code <<= 1;
            si++;
        }

        for (p = 0; p < lastp; p++) {
            table[vals[p]][0] = huffcode[p];
            table[vals[p]][1] = huffsize[p];
        }
        return table;
    }

    // =======================================================================
    // JPEG Header Writing
    // =======================================================================

    private void writeHeaders(BufferedOutputStream out) throws IOException {
        // SOI
        out.write(0xFF); out.write(0xD8);

        // APP0 (JFIF)
        byte[] jfif = {(byte)0xFF,(byte)0xE0, 0x00,0x10,
                0x4A,0x46,0x49,0x46,0x00, // "JFIF\0"
                0x01,0x01, // version 1.1
                0x00, 0x00,0x01, 0x00,0x01, 0x00,0x00};
        out.write(jfif);

        // DQT (both tables in one marker)
        byte[] dqt = new byte[134];
        dqt[0] = (byte)0xFF; dqt[1] = (byte)0xDB;
        dqt[2] = 0x00; dqt[3] = (byte)0x84; // length = 132
        int off = 4;
        for (int t = 0; t < 2; t++) {
            dqt[off++] = (byte) t; // 8-bit precision, table ID
            for (int j = 0; j < 64; j++)
                dqt[off++] = (byte) quantTables[t][JpegConstants.ZIGZAG_ORDER[j]];
        }
        out.write(dqt);

        // SOF0
        byte[] sof = new byte[19];
        sof[0] = (byte)0xFF; sof[1] = (byte)0xC0;
        sof[2] = 0x00; sof[3] = 17; // length
        sof[4] = 8; // precision
        sof[5] = (byte)((height >> 8) & 0xFF);
        sof[6] = (byte)(height & 0xFF);
        sof[7] = (byte)((width >> 8) & 0xFF);
        sof[8] = (byte)(width & 0xFF);
        sof[9] = (byte) NUM_COMPONENTS;
        int si = 10;
        for (int c = 0; c < NUM_COMPONENTS; c++) {
            sof[si++] = (byte) COMP_ID[c];
            sof[si++] = (byte) ((HSAMP[c] << 4) | VSAMP[c]);
            sof[si++] = (byte) QTABLE_NUM[c];
        }
        out.write(sof);

        // DHT (all 4 tables in one marker)
        writeDhtMarker(out);

        // SOS
        byte[] sos = new byte[14];
        sos[0] = (byte)0xFF; sos[1] = (byte)0xDA;
        sos[2] = 0x00; sos[3] = 12; // length
        sos[4] = (byte) NUM_COMPONENTS;
        si = 5;
        for (int c = 0; c < NUM_COMPONENTS; c++) {
            sos[si++] = (byte) COMP_ID[c];
            sos[si++] = (byte) ((DC_TABLE_NUM[c] << 4) | AC_TABLE_NUM[c]);
        }
        sos[si++] = 0; // Ss
        sos[si++] = 63; // Se
        sos[si++] = 0; // Ah/Al
        out.write(sos);
    }

    private void writeDhtMarker(BufferedOutputStream out) throws IOException {
        int[][] allBits = {STD_BITS_DC_LUMA, STD_BITS_AC_LUMA,
                           STD_BITS_DC_CHROMA, STD_BITS_AC_CHROMA};
        int[][] allVals = {STD_VALS_DC_LUMA, STD_VALS_AC_LUMA,
                           STD_VALS_DC_CHROMA, STD_VALS_AC_CHROMA};

        // Calculate total length
        int totalLen = 2; // length field itself
        for (int t = 0; t < 4; t++) {
            totalLen += 17; // class/id byte + 16 count bytes
            for (int l = 1; l <= 16; l++) totalLen += allBits[t][l];
        }

        out.write(0xFF); out.write(0xC4);
        out.write((totalLen >> 8) & 0xFF);
        out.write(totalLen & 0xFF);

        for (int t = 0; t < 4; t++) {
            out.write(allBits[t][0]); // class/id byte
            for (int l = 1; l <= 16; l++) out.write(allBits[t][l]);
            int count = 0;
            for (int l = 1; l <= 16; l++) count += allBits[t][l];
            for (int v = 0; v < count; v++) out.write(allVals[t][v]);
        }
    }

    // =======================================================================
    // Standard IJG Huffman tables
    // =======================================================================

    // bits[0] = class/id byte, bits[1..16] = counts per code length
    private static final int[] STD_BITS_DC_LUMA = {
            0x00, 0,1,5,1,1,1,1,1,1,0,0,0,0,0,0,0};
    private static final int[] STD_VALS_DC_LUMA = {0,1,2,3,4,5,6,7,8,9,10,11};

    private static final int[] STD_BITS_DC_CHROMA = {
            0x01, 0,3,1,1,1,1,1,1,1,1,1,0,0,0,0,0};
    private static final int[] STD_VALS_DC_CHROMA = {0,1,2,3,4,5,6,7,8,9,10,11};

    private static final int[] STD_BITS_AC_LUMA = {
            0x10, 0,2,1,3,3,2,4,3,5,5,4,4,0,0,1,0x7D};
    private static final int[] STD_VALS_AC_LUMA = {
            0x01,0x02,0x03,0x00,0x04,0x11,0x05,0x12,0x21,0x31,0x41,0x06,0x13,
            0x51,0x61,0x07,0x22,0x71,0x14,0x32,0x81,0x91,0xA1,0x08,0x23,0x42,
            0xB1,0xC1,0x15,0x52,0xD1,0xF0,0x24,0x33,0x62,0x72,0x82,0x09,0x0A,
            0x16,0x17,0x18,0x19,0x1A,0x25,0x26,0x27,0x28,0x29,0x2A,0x34,0x35,
            0x36,0x37,0x38,0x39,0x3A,0x43,0x44,0x45,0x46,0x47,0x48,0x49,0x4A,
            0x53,0x54,0x55,0x56,0x57,0x58,0x59,0x5A,0x63,0x64,0x65,0x66,0x67,
            0x68,0x69,0x6A,0x73,0x74,0x75,0x76,0x77,0x78,0x79,0x7A,0x83,0x84,
            0x85,0x86,0x87,0x88,0x89,0x8A,0x92,0x93,0x94,0x95,0x96,0x97,0x98,
            0x99,0x9A,0xA2,0xA3,0xA4,0xA5,0xA6,0xA7,0xA8,0xA9,0xAA,0xB2,0xB3,
            0xB4,0xB5,0xB6,0xB7,0xB8,0xB9,0xBA,0xC2,0xC3,0xC4,0xC5,0xC6,0xC7,
            0xC8,0xC9,0xCA,0xD2,0xD3,0xD4,0xD5,0xD6,0xD7,0xD8,0xD9,0xDA,0xE1,
            0xE2,0xE3,0xE4,0xE5,0xE6,0xE7,0xE8,0xE9,0xEA,0xF1,0xF2,0xF3,0xF4,
            0xF5,0xF6,0xF7,0xF8,0xF9,0xFA};

    private static final int[] STD_BITS_AC_CHROMA = {
            0x11, 0,2,1,2,4,4,3,4,7,5,4,4,0,1,2,0x77};
    private static final int[] STD_VALS_AC_CHROMA = {
            0x00,0x01,0x02,0x03,0x11,0x04,0x05,0x21,0x31,0x06,0x12,0x41,0x51,
            0x07,0x61,0x71,0x13,0x22,0x32,0x81,0x08,0x14,0x42,0x91,0xA1,0xB1,
            0xC1,0x09,0x23,0x33,0x52,0xF0,0x15,0x62,0x72,0xD1,0x0A,0x16,0x24,
            0x34,0xE1,0x25,0xF1,0x17,0x18,0x19,0x1A,0x26,0x27,0x28,0x29,0x2A,
            0x35,0x36,0x37,0x38,0x39,0x3A,0x43,0x44,0x45,0x46,0x47,0x48,0x49,
            0x4A,0x53,0x54,0x55,0x56,0x57,0x58,0x59,0x5A,0x63,0x64,0x65,0x66,
            0x67,0x68,0x69,0x6A,0x73,0x74,0x75,0x76,0x77,0x78,0x79,0x7A,0x82,
            0x83,0x84,0x85,0x86,0x87,0x88,0x89,0x8A,0x92,0x93,0x94,0x95,0x96,
            0x97,0x98,0x99,0x9A,0xA2,0xA3,0xA4,0xA5,0xA6,0xA7,0xA8,0xA9,0xAA,
            0xB2,0xB3,0xB4,0xB5,0xB6,0xB7,0xB8,0xB9,0xBA,0xC2,0xC3,0xC4,0xC5,
            0xC6,0xC7,0xC8,0xC9,0xCA,0xD2,0xD3,0xD4,0xD5,0xD6,0xD7,0xD8,0xD9,
            0xDA,0xE2,0xE3,0xE4,0xE5,0xE6,0xE7,0xE8,0xE9,0xEA,0xF2,0xF3,0xF4,
            0xF5,0xF6,0xF7,0xF8,0xF9,0xFA};
}
