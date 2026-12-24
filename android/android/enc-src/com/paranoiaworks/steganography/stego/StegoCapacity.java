package com.paranoiaworks.steganography.stego;

/**
 * Pre-embedding capacity estimation for the two steganographic algorithms.
 *
 * <p>Both methods take the quantized DCT coefficient array of the (already
 * scaled) carrier and return the maximum number of <b>encrypted</b> payload
 * bytes that can be embedded — i.e. the ceiling that the actual embed step
 * ({@code Encryptor.exportSteganogram}) measures against the encrypted byte
 * array {@code encryptPayloadVer3(payload)}.
 *
 * <p>The formulas are byte-exact mirrors of the embedders so the live capacity
 * readout matches what the embed will actually accept:
 * <ul>
 *   <li>{@code F5Embed} (core) — capacity estimation block + (1,n,k) code
 *       selection + 4-byte header.</li>
 *   <li>{@code JuniwardAlgorithm} + {@code StcEmbed} — non-zero AC coefficient
 *       count, 32-element STC header, and the {@code w = (n - 32) / msgBits >= 2}
 *       constraint.</li>
 * </ul>
 *
 * Pure coefficient math; no engine or JPEG dependencies, so it can be unit-tested
 * against synthetic coefficient arrays.
 */
public final class StegoCapacity {

    /** Bytes consumed by the F5 32-bit length header. */
    private static final int F5_HEADER_BYTES = 4;

    /** Embeddable coefficients consumed by the J-UNIWARD/STC LSB header. */
    private static final int JUNIWARD_HEADER_COEFFS = 32;

    private StegoCapacity() {
    }

    /**
     * Maximum encrypted payload size (bytes) embeddable with J-UNIWARD + STC.
     *
     * <p>Mirrors {@code JuniwardAlgorithm.embed}: usable cover elements are the
     * non-DC, non-zero coefficients ({@code n}); the first
     * {@value #JUNIWARD_HEADER_COEFFS} are spent on the header; and
     * {@code StcEmbed} requires {@code w = (n - 32) / msgBits >= 2}, i.e.
     * {@code msgBits <= (n - 32) / 2}, i.e. {@code dataLen <= (n - 32) / 16}.
     *
     * @param coeff      flat quantized DCT coefficient array
     * @param coeffCount number of valid coefficients in {@code coeff}
     * @return max encrypted bytes, or 0 if the carrier cannot even hold the header
     */
    public static int juniwardMaxBytes(int[] coeff, int coeffCount) {
        int nonZeroAc = 0;
        for (int i = 0; i < coeffCount; i++) {
            if (i % 64 == 0) continue;        // skip DC
            if (coeff[i] != 0) nonZeroAc++;
        }
        if (nonZeroAc < JUNIWARD_HEADER_COEFFS) return 0;
        int cap = (nonZeroAc - JUNIWARD_HEADER_COEFFS) / 16;
        return Math.max(0, cap);
    }

    /**
     * Maximum encrypted payload size (bytes) embeddable with F5.
     *
     * <p>Mirrors {@code F5Embed.embed}'s capacity estimation: count non-DC ones
     * ({@code +/-1}) and zeros, derive {@code large} and
     * {@code expected = large + (int)(0.49 * ones)}, then evaluate the usable
     * byte count for each {@code (1,n,k)} code {@code i = 1..7}. The achievable
     * maximum is the largest usable value (at {@code i = 1}); the 4-byte length
     * header is then subtracted.
     *
     * @param coeff      flat quantized DCT coefficient array
     * @param coeffCount number of valid coefficients in {@code coeff}
     * @return max encrypted bytes, never negative
     */
    public static int f5MaxBytes(int[] coeff, int coeffCount) {
        int ones = 0, zeros = 0;
        for (int x = 0; x < coeffCount; x++) {
            if (x % 64 == 0) continue;        // skip DC
            if (coeff[x] == 0) zeros++;
            else if (coeff[x] == 1 || coeff[x] == -1) ones++;
        }
        int large = coeffCount - zeros - ones - coeffCount / 64;
        int expected = large + (int) (0.49 * ones);

        int best = 0;
        for (int i = 1; i < 8; i++) {
            int ni = (1 << i) - 1;
            int usable = expected * i / ni - expected * i / ni % ni;
            usable /= 8;
            if (usable > best) best = usable;
        }
        return Math.max(0, best - F5_HEADER_BYTES);
    }
}
