/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.airlift.compress.zstd;

import io.airlift.compress.IncompatibleJvmException;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.nio.Buffer;
import java.nio.ByteOrder;

import static java.lang.String.format;

final class UnsafeUtil
{
    public static final Unsafe UNSAFE;
    private static final long ADDRESS_OFFSET;

    // [PFTE] Android/J2ObjC compatibility shim: sun.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET is a static
    // field on OpenJDK's Unsafe but is absent from Android's libcore Unsafe, so the upstream
    // `import static sun.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET` fails to link there. We publish the same
    // value via the portable instance method arrayBaseOffset(byte[].class) and redirect the four
    // decode TUs (FiniteStateEntropy, XxHash64, ZstdDecompressor, ZstdFrameDecompressor) to import it.
    public static final int ARRAY_BYTE_BASE_OFFSET;

    // [PFTE] 32-bit ARM (armv7) raises SIGBUS on an UNALIGNED 64-bit access: Unsafe.getLong/putLong
    // compile to LDRD/STRD, which require 8-byte alignment, whereas the 32-bit LDR/LDRH/STR behind
    // getInt/getShort/putInt allow unaligned access. aircompressor reads/writes 64 bits at arbitrary
    // (bit-stream-derived) offsets, so on 32-bit ARM we split each 64-bit access into two
    // unaligned-safe 32-bit ops (see getLong/putLong below); the decoder's UNSAFE.getLong/putLong call
    // sites are routed through those helpers. False (fast single Unsafe.getLong/putLong) on
    // x86/x86_64/arm64, which all handle unaligned access in hardware.
    private static final boolean SPLIT_UNALIGNED_64 = is32BitArm();

    private static boolean is32BitArm() {
        String arch = System.getProperty("os.arch", "").toLowerCase();
        return (arch.startsWith("arm") || arch.startsWith("aarch")) && !arch.contains("64");
    }

    private UnsafeUtil() {}

    static {
        ByteOrder order = ByteOrder.nativeOrder();
        if (!order.equals(ByteOrder.LITTLE_ENDIAN)) {
            throw new IncompatibleJvmException(format("Zstandard requires a little endian platform (found %s)", order));
        }

        try {
            Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            UNSAFE = (Unsafe) theUnsafe.get(null);
        }
        catch (Exception e) {
            throw new IncompatibleJvmException("Zstandard requires access to sun.misc.Unsafe");
        }

        try {
            // fetch the address field for direct buffers
            ADDRESS_OFFSET = UNSAFE.objectFieldOffset(Buffer.class.getDeclaredField("address"));
        }
        catch (NoSuchFieldException e) {
            throw new IncompatibleJvmException("Zstandard requires access to java.nio.Buffer raw address field");
        }

        ARRAY_BYTE_BASE_OFFSET = UNSAFE.arrayBaseOffset(byte[].class); // [PFTE] portable replacement for sun.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET
    }

    public static long getAddress(Buffer buffer)
    {
        if (!buffer.isDirect()) {
            throw new IllegalArgumentException("buffer is not direct");
        }

        return UNSAFE.getLong(buffer, ADDRESS_OFFSET);
    }

    /**
     * [PFTE] Unaligned-safe 64-bit read. On 32-bit ARM, assembles the value from two unaligned-safe
     * 32-bit reads (little-endian) to avoid the LDRD-on-unaligned SIGBUS; everywhere else it is the
     * single native {@code Unsafe.getLong}. aircompressor's getLong call sites are routed here.
     */
    public static long getLong(Object base, long address)
    {
        if (!SPLIT_UNALIGNED_64) {
            return UNSAFE.getLong(base, address);
        }
        return (UNSAFE.getInt(base, address) & 0xFFFFFFFFL) | (((long) UNSAFE.getInt(base, address + 4)) << 32);
    }

    /**
     * [PFTE] Unaligned-safe 64-bit write - the put counterpart of {@link #getLong}.
     */
    public static void putLong(Object base, long address, long value)
    {
        if (!SPLIT_UNALIGNED_64) {
            UNSAFE.putLong(base, address, value);
            return;
        }
        UNSAFE.putInt(base, address, (int) value);
        UNSAFE.putInt(base, address + 4, (int) (value >>> 32));
    }

    /**
     * [PFTE] Portable 5-arg memory copy. OpenJDK's {@code Unsafe.copyMemory(Object,long,Object,long,long)}
     * is ABSENT from Android's libcore {@code sun.misc.Unsafe} (which exposes only the 3-arg address form),
     * so the vendored aircompressor decoder's {@code UNSAFE.copyMemory(...)} sites throw NoSuchMethodError
     * on Android and break the pure-Java zstd fallback. This forward copy - 8 bytes at a time through the
     * unaligned-safe {@link #getLong}/{@link #putLong}, then a byte tail - uses only Unsafe primitives that
     * exist on every target, and is correct for the decoder's NON-overlapping copies (raw block, literals,
     * xxhash buffer). On x86/x86_64/arm64 the behaviour matches the native copyMemory the JVM would use.
     */
    public static void copyMemory(Object srcBase, long srcAddress, Object destBase, long destAddress, long bytes)
    {
        long i = 0;
        for (; i + 8 <= bytes; i += 8) {
            putLong(destBase, destAddress + i, getLong(srcBase, srcAddress + i));
        }
        for (; i < bytes; i++) {
            UNSAFE.putByte(destBase, destAddress + i, UNSAFE.getByte(srcBase, srcAddress + i));
        }
    }
}
