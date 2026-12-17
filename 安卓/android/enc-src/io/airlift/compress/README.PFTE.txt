Vendored: aircompressor — Zstandard DECODE-ONLY subset
======================================================

Upstream : aircompressor (https://github.com/airlift/aircompressor)
Artifact : io.airlift:aircompressor:0.27   (Maven Central)
License  : Apache License 2.0  (each file retains its original header)
Sources  : aircompressor-0.27-sources.jar
           SHA-1 ff6cc42cd53af9bd8098867a00a1f1e2f4bd0abb  (verified against Maven Central)

WHY THIS IS HERE
----------------
PFTE compresses ZIP entries with Zstandard (ZIP method 93). Encoding is done by the native
libzstd folded into the `pwncenc` library. This vendored pure-Java code is the DECODE-ONLY
FALLBACK: it lets a zstd entry open when the native codec is unavailable (a JVM where pwncenc
failed to load; an Android build before its NDK zstd is wired). It is reached via
com.paranoiaworks.sse.ZstdFallback <- com.paranoiaworks.sse.NativeZstd#decompress.

There is intentionally NO usable pure-Java zstd ENCODER here: the top-level compressors
(ZstdCompressor, ZstdFrameCompressor, SequenceEncoder, the block compressors, the Huffman
encoder, CompressionParameters, the stream wrappers) and the Hadoop glue were NOT vendored.
Only the shared low-level FSE/Huffman primitives remain (some carry compress-side methods that
are never called). Encode stays native-only.

0.27 is the last Unsafe-based (Java 8 compatible) release line; aircompressor 2.x requires the
Java 22 Foreign Function & Memory API and is unsuitable for Java 8 / Android / J2ObjC.

FILES VENDORED (16)
-------------------
  io/airlift/compress/        Decompressor, MalformedInputException, IncompatibleJvmException
  io/airlift/compress/zstd/   ZstdDecompressor, ZstdFrameDecompressor, FseTableReader,
                              FiniteStateEntropy, Huffman, BitInputStream, BitOutputStream,
                              XxHash64, Util, Constants, UnsafeUtil, FrameHeader, FseCompressionTable

MODIFICATIONS (search the tree for the tag "[PFTE]")
----------------------------------------------------
1. Android/J2ObjC Unsafe shim. Upstream imports `sun.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET`, a static
   field present on OpenJDK's Unsafe but ABSENT from Android's libcore Unsafe (link error). Fix:
     - UnsafeUtil.java: add `public static final int ARRAY_BYTE_BASE_OFFSET`, assigned from the
       portable instance method `UNSAFE.arrayBaseOffset(byte[].class)`.
     - FiniteStateEntropy.java, XxHash64.java, ZstdDecompressor.java, ZstdFrameDecompressor.java:
       redirect the import to `io.airlift.compress.zstd.UnsafeUtil.ARRAY_BYTE_BASE_OFFSET`.
2. Util.java: removed the compress-only method `cycleLog(int, CompressionParameters.Strategy)`.
   It was the ONLY reference to CompressionParameters, which transitively pulls in the entire
   block-compressor encoder. Decode never calls it.
3. 32-bit ARM (armv7) alignment safety. Unsafe.getLong/putLong compile to LDRD/STRD, which SIGBUS-fault
   on an UNALIGNED address on 32-bit ARM (verified: HotSpot/Temurin-8 arm32 crashed in Unsafe_GetLong on
   the Huffman/FSE bit-stream; the 32-bit getInt/getShort are unaligned-safe there). UnsafeUtil now
   provides getLong/putLong that, on 32-bit ARM ONLY, split each 64-bit access into two unaligned-safe
   32-bit ops (little-endian); the single native Unsafe.getLong/putLong is kept on x86/x86_64/arm64. The
   UNSAFE.getLong/putLong call sites in BitInputStream, XxHash64, ZstdFrameDecompressor and
   BitOutputStream were redirected to those helpers (UnsafeUtil's own getAddress getLong - an aligned
   field read - was left as-is).

Aside from the [PFTE]-tagged changes above, every file is byte-for-byte upstream (diff against the
0.27 sources jar to verify).

IMPORTANT RUNTIME CONSTRAINT (J2ObjC / Apple)
---------------------------------------------
This decoder uses sun.misc.Unsafe. On the JVM and Android - including 32-bit ARM via the alignment-safe
helpers above - it is correct. It MUST NOT run under J2ObjC/jre_emul, whose Unsafe implements
getInt/getLong as ALIGNED ATOMIC operations and silently corrupts the unaligned accesses (a different
failure than armv7's fault, and not addressed by the 64-bit split). The Apple build uses the native
ZstdBridge exclusively and never calls this fallback.
