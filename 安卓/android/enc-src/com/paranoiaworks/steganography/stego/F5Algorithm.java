package com.paranoiaworks.steganography.stego;

import com.paranoiaworks.steganography.core.F5Embed;
import com.paranoiaworks.steganography.core.F5Extract;

public final class F5Algorithm implements StegoAlgorithm {
    @Override
    public void embed(int[] coeff, int coeffCount, byte[] data, byte[] key, EmbedContext context) throws Exception {
        F5Embed.embed(coeff, coeffCount, data, key);
    }

    @Override
    public byte[] extract(int[] coefficients, int coeffCount, byte[] key) throws Exception {
        return F5Extract.extract(coefficients, coeffCount, key);
    }
}
