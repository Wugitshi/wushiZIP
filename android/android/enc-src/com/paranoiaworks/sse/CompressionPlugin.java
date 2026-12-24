package com.paranoiaworks.sse;

/**
 * Pluggable alternative compression codec for the Version-3 text/file payload.
 *
 * <p>The default codec is LZMA (built into {@link Encryptor}). The desktop app may install an
 * alternative — currently an experimental Kanzi codec — via {@link Encryptor#altCompression}. The
 * shared engine only ever references THIS interface, so the Android copy and the j2objc-translated
 * Apple build (which never install a plugin) stay pure-LZMA and dependency-free.
 *
 * <p>The compression method is NOT stored in the format. On decrypt the engine sniffs the (already
 * EAX-authenticated) bytes: the fixed LZMA header {@code 5D 00 00 10 00} is recognised as LZMA, and
 * anything else is handed to the installed plugin. Implementations MUST therefore guarantee their
 * output never begins with that 5-byte marker (e.g. by prefixing a small tag byte &lt; 0x5D).
 */
public interface CompressionPlugin {

    /**
     * Compress {@code data}. The engine uses the result only if it is strictly shorter than the
     * input (otherwise it stores the payload uncompressed), so returning something &gt;= the input
     * length is a valid "could not help" signal.
     */
    byte[] compress(byte[] data) throws Exception;

    /** Inverse of {@link #compress}. */
    byte[] decompress(byte[] data) throws Exception;
}
