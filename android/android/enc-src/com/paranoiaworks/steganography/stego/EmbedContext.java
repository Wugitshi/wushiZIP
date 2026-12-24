package com.paranoiaworks.steganography.stego;

/**
 * Context passed to embedding algorithms during JPEG encoding.
 * Provides access to spatial luminance data and quantization tables
 * needed by content-adaptive algorithms like J-UNIWARD.
 */
public final class EmbedContext {
    /** Spatial luminance (Y channel) as doubles, row-major, dimensions yWidth × yHeight */
    public final double[] spatialY;
    public final int yWidth;
    public final int yHeight;
    /** Quantization table for luminance (64 values, raster order within 8×8 block) */
    public final int[] quantTable;

    public EmbedContext(double[] spatialY, int yWidth, int yHeight, int[] quantTable) {
        this.spatialY = spatialY;
        this.yWidth = yWidth;
        this.yHeight = yHeight;
        this.quantTable = quantTable;
    }
}
