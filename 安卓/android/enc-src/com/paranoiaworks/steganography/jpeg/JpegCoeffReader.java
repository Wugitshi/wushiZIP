/*
 * F5 Steganography
 * SPDX-License-Identifier: MIT
 *
 * JPEG coefficient reader: parses a JPEG file and extracts quantized
 * DCT coefficients without performing inverse DCT or pixel reconstruction.
 *
 * This is a clean-room implementation based on the public ITU-T T.81
 * (ISO/IEC 10918-1) JPEG specification. The Huffman decoding algorithm
 * follows the standard's Annex F flowcharts.
 *
 * Reference: Apache Commons Imaging JpegDecoder (Apache 2.0) was used
 * as architectural reference for the marker parsing structure.
 */
package com.paranoiaworks.steganography.jpeg;

import java.io.*;

/**
 * Reads a JPEG file and returns the quantized DCT coefficients.
 * Only supports baseline sequential JPEG (SOF0).
 */
public final class JpegCoeffReader {

    // Frame parameters (SOF0)
    private int imageWidth, imageHeight;
    private int numComponents;
    private int[] compId;       // component identifiers
    private int[] compH;        // horizontal sampling factors
    private int[] compV;        // vertical sampling factors
    private int[] compQtId;     // quantization table selector

    // Quantization tables (up to 4, indexed by Tq)
    private final int[][] quantTables = new int[4][];

    // Huffman tables: [0]=DC0, [1]=AC0, [2]=DC1, [3]=AC1
    private final int[][] huffVal = new int[4][];
    private final int[][] huffMinCode = new int[4][];
    private final int[][] huffMaxCode = new int[4][];
    private final int[][] huffValPtr = new int[4][];

    // Restart interval
    private int restartInterval = 0;

    // Bit reader state
    private InputStream input;
    private int bitBuffer;
    private int bitsLeft;

    /**
     * Result of reading JPEG coefficients.
     */
    public static final class CoeffData {
        /** Quantized DCT coefficients, flat array in MCU order.
         *  Layout: for each MCU, for each component, for each sub-block:
         *  64 coefficients in zigzag order (as produced by Huffman decode). */
        public final int[] coefficients;
        /** Number of valid coefficients in the array. */
        public final int count;
        public final int width, height, numComponents;
        public final int[] hSamp, vSamp;
        /** Quantization tables indexed by component's QT selector.
         *  Each table is 64 values in zigzag order (as stored in the JPEG DQT marker). */
        public final int[][] quantTables;

        CoeffData(int[] coefficients, int count, int w, int h, int nc,
                  int[] hs, int[] vs, int[][] qt) {
            this.coefficients = coefficients;
            this.count = count;
            this.width = w; this.height = h;
            this.numComponents = nc;
            this.hSamp = hs; this.vSamp = vs;
            this.quantTables = qt;
        }
    }

    /**
     * Read quantized DCT coefficients from a JPEG byte array.
     */
    public CoeffData readCoefficients(byte[] jpegData) throws IOException {
        return readCoefficients(new ByteArrayInputStream(jpegData));
    }

    /**
     * Read quantized DCT coefficients from a JPEG input stream.
     */
    public CoeffData readCoefficients(InputStream is) throws IOException {
        DataInputStream dis = new DataInputStream(new BufferedInputStream(is));

        // Parse markers until SOS
        parseMarkers(dis);

        // Set up bit reader for entropy-coded data
        this.input = dis;
        this.bitBuffer = 0;
        this.bitsLeft = 0;

        // Read SOS header
        int sosLen = read16(dis);
        int sosNs = dis.readUnsignedByte();
        int[] sosTd = new int[sosNs]; // DC table selectors
        int[] sosTa = new int[sosNs]; // AC table selectors
        int[] sosCompIdx = new int[sosNs]; // index into frame components

        for (int i = 0; i < sosNs; i++) {
            int cs = dis.readUnsignedByte();
            int tdta = dis.readUnsignedByte();
            sosTd[i] = tdta >> 4;
            sosTa[i] = tdta & 0x0F;
            // Map component selector to frame component index
            sosCompIdx[i] = -1;
            for (int j = 0; j < numComponents; j++) {
                if (compId[j] == cs) { sosCompIdx[i] = j; break; }
            }
            if (sosCompIdx[i] < 0)
                throw new IOException("SOS references unknown component " + cs);
        }
        dis.readUnsignedByte(); // Ss
        dis.readUnsignedByte(); // Se
        dis.readUnsignedByte(); // Ah/Al

        // Calculate block counts and allocate coefficient array
        int maxH = 0, maxV = 0;
        for (int i = 0; i < numComponents; i++) {
            maxH = Math.max(maxH, compH[i]);
            maxV = Math.max(maxV, compV[i]);
        }

        int mcuWidth = maxH * 8;
        int mcuHeight = maxV * 8;
        int xMCUs = (imageWidth + mcuWidth - 1) / mcuWidth;
        int yMCUs = (imageHeight + mcuHeight - 1) / mcuHeight;

        // Count total coefficients
        int blocksPerMCU = 0;
        for (int i = 0; i < numComponents; i++) {
            blocksPerMCU += compH[i] * compV[i];
        }
        int totalCoeffs = xMCUs * yMCUs * blocksPerMCU * 64;
        int[] coeffs = new int[totalCoeffs];
        int pos = 0;

        // DC prediction per component
        int[] pred = new int[numComponents];
        int mcuCount = 0;
        int[] zz = new int[64]; // zigzag-ordered coefficients for one block

        // Main MCU decode loop
        for (int my = 0; my < yMCUs; my++) {
            for (int mx = 0; mx < xMCUs; mx++) {
                // Decode one MCU
                for (int sc = 0; sc < sosNs; sc++) {
                    int ci = sosCompIdx[sc];
                    int dcTbl = sosTd[sc] * 2;     // DC table index
                    int acTbl = sosTa[sc] * 2 + 1;  // AC table index

                    for (int v = 0; v < compV[ci]; v++) {
                        for (int h = 0; h < compH[ci]; h++) {
                            // Decode DC coefficient
                            int t = huffDecode(dcTbl);
                            int diff = (t == 0) ? 0 : huffReceive(t);
                            diff = huffExtend(diff, t);
                            zz[0] = pred[ci] + diff;
                            pred[ci] = zz[0];

                            // Decode AC coefficients
                            for (int k = 1; k < 64; k++) zz[k] = 0;
                            int k = 1;
                            while (k < 64) {
                                int rs = huffDecode(acTbl);
                                int ssss = rs & 0x0F;
                                int rrrr = rs >> 4;
                                if (ssss == 0) {
                                    if (rrrr == 15) {
                                        k += 16; // ZRL: skip 16 zeros
                                    } else {
                                        break;   // EOB: rest are zeros
                                    }
                                } else {
                                    k += rrrr;
                                    zz[k] = huffReceive(ssss);
                                    zz[k] = huffExtend(zz[k], ssss);
                                    k++;
                                }
                            }

                            // Store coefficients
                            System.arraycopy(zz, 0, coeffs, pos, 64);
                            pos += 64;
                        }
                    }
                }

                // Handle restart markers
                mcuCount++;
                if (restartInterval > 0 && mcuCount == restartInterval) {
                    mcuCount = 0;
                    bitsLeft = 0; // reset bit reader
                    for (int i = 0; i < numComponents; i++) pred[i] = 0;
                    // Skip restart marker (FF Dx)
                    skipRestartMarker();
                }
            }
        }

        // Build quantization table array for CoeffData
        // Clone each table; compQtId maps component index to QT index
        int[][] qtClone = new int[numComponents][];
        for (int i = 0; i < numComponents; i++) {
            int tq = compQtId[i];
            qtClone[i] = (quantTables[tq] != null) ? quantTables[tq].clone() : new int[64];
        }

        return new CoeffData(coeffs, pos, imageWidth, imageHeight,
                numComponents, compH.clone(), compV.clone(), qtClone);
    }

    // ---- Marker parsing ----

    private void parseMarkers(DataInputStream dis) throws IOException {
        // Expect SOI
        if (dis.readUnsignedByte() != 0xFF || dis.readUnsignedByte() != JpegConstants.SOI) {
            throw new IOException("Not a JPEG file (missing SOI)");
        }

        while (true) {
            int ff = dis.readUnsignedByte();
            if (ff != 0xFF) throw new IOException("Expected marker, got 0x" + Integer.toHexString(ff));

            int marker = dis.readUnsignedByte();
            // Skip padding FFs
            while (marker == 0xFF) marker = dis.readUnsignedByte();

            if (marker == JpegConstants.SOS) return; // SOS found, stop parsing
            if (marker == JpegConstants.EOI) throw new IOException("Unexpected EOI before SOS");

            switch (marker) {
                case JpegConstants.SOF0: parseSOF0(dis); break;
                case JpegConstants.DHT:  parseDHT(dis);  break;
                case JpegConstants.DQT:  parseDQT(dis);  break;
                case JpegConstants.DRI:  parseDRI(dis);  break;
                default:
                    // Skip unknown marker segment (APPn, COM, etc.)
                    int len = read16(dis);
                    dis.skipBytes(len - 2);
                    break;
            }
        }
    }

    private void parseSOF0(DataInputStream dis) throws IOException {
        int len = read16(dis);
        int precision = dis.readUnsignedByte();
        imageHeight = read16(dis);
        imageWidth = read16(dis);
        numComponents = dis.readUnsignedByte();

        compId = new int[numComponents];
        compH = new int[numComponents];
        compV = new int[numComponents];
        compQtId = new int[numComponents];

        for (int i = 0; i < numComponents; i++) {
            compId[i] = dis.readUnsignedByte();
            int hv = dis.readUnsignedByte();
            compH[i] = hv >> 4;
            compV[i] = hv & 0x0F;
            compQtId[i] = dis.readUnsignedByte();
        }
    }

    private void parseDHT(DataInputStream dis) throws IOException {
        int len = read16(dis) - 2;
        while (len > 0) {
            int tcth = dis.readUnsignedByte(); len--;
            int tc = tcth >> 4;    // 0=DC, 1=AC
            int th = tcth & 0x0F;  // table index
            int tblIdx = th * 2 + tc; // 0=DC0, 1=AC0, 2=DC1, 3=AC1

            // Read BITS (counts per code length 1-16)
            int[] bits = new int[17];
            int totalCodes = 0;
            for (int i = 1; i <= 16; i++) {
                bits[i] = dis.readUnsignedByte(); len--;
                totalCodes += bits[i];
            }

            // Read HUFFVAL
            int[] vals = new int[totalCodes];
            for (int i = 0; i < totalCodes; i++) {
                vals[i] = dis.readUnsignedByte(); len--;
            }
            huffVal[tblIdx] = vals;

            // Generate decoder tables per ITU-T T.81 Annex F.15
            // Generate HUFFSIZE
            int[] huffSize = new int[totalCodes + 1];
            int p = 0;
            for (int l = 1; l <= 16; l++) {
                for (int j = 0; j < bits[l]; j++) {
                    huffSize[p++] = l;
                }
            }
            huffSize[p] = 0;

            // Generate HUFFCODE
            int[] huffCode = new int[totalCodes + 1];
            int code = 0;
            int si = huffSize[0];
            p = 0;
            while (huffSize[p] != 0) {
                while (huffSize[p] == si) {
                    huffCode[p++] = code++;
                }
                code <<= 1;
                si++;
            }

            // Build MINCODE, MAXCODE, VALPTR tables
            int[] minCode = new int[17];
            int[] maxCode = new int[18];
            int[] valPtr = new int[17];
            int j = 0;
            for (int i = 1; i <= 16; i++) {
                if (bits[i] == 0) {
                    maxCode[i] = -1;
                } else {
                    valPtr[i] = j;
                    minCode[i] = huffCode[j];
                    j += bits[i] - 1;
                    maxCode[i] = huffCode[j++];
                }
            }

            huffMinCode[tblIdx] = minCode;
            huffMaxCode[tblIdx] = maxCode;
            huffValPtr[tblIdx] = valPtr;
        }
    }

    private void parseDQT(DataInputStream dis) throws IOException {
        int len = read16(dis) - 2;
        while (len > 0) {
            int pqtq = dis.readUnsignedByte(); len--;
            int pq = pqtq >> 4;    // precision (0=8-bit, 1=16-bit)
            int tq = pqtq & 0x0F;  // table index
            int[] table = new int[64];
            for (int i = 0; i < 64; i++) {
                if (pq == 0) {
                    table[i] = dis.readUnsignedByte(); len--;
                } else {
                    table[i] = read16(dis); len -= 2;
                }
            }
            quantTables[tq] = table;
        }
    }

    private void parseDRI(DataInputStream dis) throws IOException {
        read16(dis); // length (always 4)
        restartInterval = read16(dis);
    }

    // ---- Huffman decoding (ITU-T T.81 Annex F) ----

    /** DECODE procedure: decode one Huffman symbol. */
    private int huffDecode(int tblIdx) throws IOException {
        int code = nextBit();
        int i = 1;
        while (code > huffMaxCode[tblIdx][i]) {
            code = (code << 1) | nextBit();
            i++;
            if (i > 16) throw new IOException("Invalid Huffman code (>16 bits)");
        }
        int j = huffValPtr[tblIdx][i] + code - huffMinCode[tblIdx][i];
        return huffVal[tblIdx][j];
    }

    /** RECEIVE procedure: read n bits from stream. */
    private int huffReceive(int nBits) throws IOException {
        int v = 0;
        for (int i = 0; i < nBits; i++) {
            v = (v << 1) | nextBit();
        }
        return v;
    }

    /** EXTEND procedure: sign-extend a partial value. */
    private static int huffExtend(int v, int t) {
        int vt = 1 << (t - 1);
        if (v < vt) {
            v += (-1 << t) + 1;
        }
        return v;
    }

    // ---- Bit-level I/O with byte stuffing ----

    private int nextBit() throws IOException {
        if (bitsLeft == 0) {
            bitBuffer = input.read();
            if (bitBuffer < 0) throw new IOException("Unexpected end of entropy data");
            if (bitBuffer == 0xFF) {
                int next = input.read(); // should be 0x00 (stuffed byte)
                // if it's a marker (non-zero), we'd handle it but for baseline
                // sequential this shouldn't happen mid-MCU
            }
            bitsLeft = 8;
        }
        bitsLeft--;
        return (bitBuffer >> bitsLeft) & 1;
    }

    private void skipRestartMarker() throws IOException {
        // After restart interval, expect FF Dx marker
        int b1 = input.read();
        if (b1 == 0xFF) {
            int b2 = input.read(); // Dx (D0-D7)
            // RST marker consumed, continue
        }
        // If not a clean marker, the bit reader reset will handle it
    }

    private static int read16(DataInputStream dis) throws IOException {
        int hi = dis.readUnsignedByte();
        int lo = dis.readUnsignedByte();
        return (hi << 8) | lo;
    }
}
