package com.paranoiaworks.sse.ziptool;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

import sse.org.bouncycastle.crypto.digests.SHA1Digest;
import sse.org.bouncycastle.crypto.engines.AESEngine;
import sse.org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator;
import sse.org.bouncycastle.crypto.macs.HMac;
import sse.org.bouncycastle.crypto.params.KeyParameter;

/**
 * The encryption standard ZIP tools understand: WinZip AES (AE-1 / AE-2, method 99) - written as AE-2 with
 * AES-256 - and, for reading only, the traditional PKWARE encryption ("ZipCrypto").
 * <p>
 * Both are far weaker than the File Encryptor's own format: names, sizes and the folder structure stay
 * readable, and the AES key comes from PBKDF2-HMAC-SHA1 with only 1000 iterations (ZipCrypto is broken
 * outright). The UI says so every time.
 * <p>
 * AES entry data: salt (8/12/16 bytes) | password verifier (2) | AES-CTR ciphertext | HMAC-SHA1-80 of the
 * ciphertext. Keys: PBKDF2-HMAC-SHA1(password, salt, 1000) gives the AES key, the HMAC key and the verifier.
 * The counter is WinZip's: a little-endian block number starting at 1. Every entry has its own random salt -
 * one salt for two entries would encrypt both with the same key stream.
 *
 * @author Paranoia Works
 */
public final class ZipEncryption {

    private ZipEncryption() { }

    /** Compression method of a WinZip AES entry; the real one is in the AES extra field. */
    public static final int AES_METHOD = 99;
    /** The WinZip AES extra field. */
    public static final int AES_EXTRA_ID = 0x9901;
    /** Vendor versions: AE-1 keeps the CRC, AE-2 stores 0 (the MAC authenticates the data). */
    public static final int AE_1 = 1;
    public static final int AE_2 = 2;
    /** Key strength codes of the AES extra field: 1 = 128, 2 = 192, 3 = 256 bits. */
    public static final int STRENGTH_256 = 3;
    /** Version needed to extract an AES entry. */
    public static final int AES_VERSION_NEEDED = 51;

    static final int PBKDF2_ITERATIONS = 1000;
    static final int VERIFIER_LENGTH = 2;
    static final int MAC_LENGTH = 10;
    static final int ZIPCRYPTO_HEADER_LENGTH = 12;

    /** Salt bytes for a strength code; -1 if the code is not one of AES. */
    static int saltLength(int strength) {
        switch (strength) {
            case 1: return 8;
            case 2: return 12;
            case 3: return 16;
            default: return -1;
        }
    }

    static int keyLength(int strength) {
        return strength == 1 ? 16 : (strength == 2 ? 24 : 32);
    }

    /** Bytes AES adds to an entry's data: salt, verifier and MAC (28 for AES-256). */
    public static int aesOverhead(int strength) {
        return saltLength(strength) + VERIFIER_LENGTH + MAC_LENGTH;
    }

    /**
     * A password as UTF-8 - the bytes WinZip AES, 7-Zip and this tool derive the key from - without a String
     * copy of it. The caller wipes the result.
     */
    public static byte[] passwordBytes(char[] password) {
        ByteBuffer bb = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
        byte[] out = new byte[bb.remaining()];
        bb.get(out);
        if (bb.hasArray()) Arrays.fill(bb.array(), (byte) 0);
        return out;
    }

    /** PBKDF2-HMAC-SHA1: AES key, HMAC key and the 2-byte verifier, in this order. */
    private static byte[] deriveKeys(byte[] password, byte[] salt, int keyLength) {
        PKCS5S2ParametersGenerator g = new PKCS5S2ParametersGenerator(new SHA1Digest());
        g.init(password, salt, PBKDF2_ITERATIONS);
        KeyParameter kp = (KeyParameter) g.generateDerivedParameters((2 * keyLength + VERIFIER_LENGTH) * 8);
        return kp.getKey();
    }

    /** Something that decrypts an entry's data in place as it is read. */
    interface Decryptor {
        void decrypt(byte[] b, int off, int len);
    }

    // ------------------------------------------------------------------ AES

    /** AES in WinZip's counter mode: the key stream is AES(counter), the counter a little-endian block number from 1. */
    private static final class AesCtr {
        private final AESEngine aes = new AESEngine();
        private final byte[] counter = new byte[16];
        private final byte[] stream = new byte[16];
        private int used = 16;                  // key-stream bytes of the current block already used

        AesCtr(byte[] key, int off, int len) {
            aes.init(true, new KeyParameter(key, off, len));
        }

        void process(byte[] b, int off, int len) {
            int end = off + len;
            while (off < end && used < 16) b[off++] ^= stream[used++];
            while (end - off >= 16) {
                nextBlock();
                for (int i = 0; i < 16; i++) b[off + i] ^= stream[i];
                off += 16;
            }
            if (off < end) {
                nextBlock();
                used = 0;
                while (off < end) b[off++] ^= stream[used++];
            }
        }

        private void nextBlock() {
            for (int i = 0; i < 16; i++) {
                if (++counter[i] != 0) break;
            }
            aes.processBlock(counter, 0, stream, 0);
            used = 16;
        }

        void wipe() {
            Arrays.fill(stream, (byte) 0);
            aes.reset();
        }
    }

    /** Encrypts one entry as AE-2, AES-256: {@link #header()} first, then the data in place, then {@link #finish()}. */
    public static final class AesEncryptor {
        private final AesCtr ctr;
        private final HMac mac = new HMac(new SHA1Digest());
        private final byte[] header;

        public AesEncryptor(byte[] password, SecureRandom random) {
            int keyLength = keyLength(STRENGTH_256);
            byte[] salt = new byte[saltLength(STRENGTH_256)];
            random.nextBytes(salt);
            byte[] keys = deriveKeys(password, salt, keyLength);
            ctr = new AesCtr(keys, 0, keyLength);
            mac.init(new KeyParameter(keys, keyLength, keyLength));
            header = new byte[salt.length + VERIFIER_LENGTH];
            System.arraycopy(salt, 0, header, 0, salt.length);
            System.arraycopy(keys, 2 * keyLength, header, salt.length, VERIFIER_LENGTH);
            Arrays.fill(keys, (byte) 0);
        }

        /** Salt and password verifier: written before the data. */
        public byte[] header() {
            return header.clone();
        }

        public void encrypt(byte[] b, int off, int len) {
            ctr.process(b, off, len);
            mac.update(b, off, len);
        }

        /** The 10-byte authentication code: written after the data. */
        public byte[] finish() {
            byte[] full = new byte[mac.getMacSize()];
            mac.doFinal(full, 0);
            ctr.wipe();
            return Arrays.copyOf(full, MAC_LENGTH);
        }
    }

    /** Decrypts one AES entry: the MAC is computed over the ciphertext as it goes, and checked at the end. */
    public static final class AesDecryptor implements Decryptor {
        private final AesCtr ctr;
        private final HMac mac = new HMac(new SHA1Digest());

        private AesDecryptor(byte[] keys, int keyLength) {
            ctr = new AesCtr(keys, 0, keyLength);
            mac.init(new KeyParameter(keys, keyLength, keyLength));
        }

        /**
         * The decryptor for an entry with this salt and verifier ({@code header}); null when the password does
         * not give the verifier - the wrong password (a wrong one passes with a chance of 1 in 65536; the MAC
         * catches that at the end).
         */
        public static AesDecryptor create(byte[] password, int strength, byte[] header) {
            int saltLength = saltLength(strength);
            int keyLength = keyLength(strength);
            byte[] salt = Arrays.copyOfRange(header, 0, saltLength);
            byte[] keys = deriveKeys(password, salt, keyLength);
            try {
                if (keys[2 * keyLength] != header[saltLength] || keys[2 * keyLength + 1] != header[saltLength + 1]) return null;
                return new AesDecryptor(keys, keyLength);
            } finally {
                Arrays.fill(keys, (byte) 0);
            }
        }

        @Override
        public void decrypt(byte[] b, int off, int len) {
            mac.update(b, off, len);
            ctr.process(b, off, len);
        }

        /** True if {@code stored} (the 10 bytes after the data) is the MAC of everything decrypted. */
        public boolean verify(byte[] stored) {
            byte[] full = new byte[mac.getMacSize()];
            mac.doFinal(full, 0);
            ctr.wipe();
            int diff = 0;
            for (int i = 0; i < MAC_LENGTH; i++) diff |= full[i] ^ stored[i];
            return diff == 0;
        }
    }

    // ------------------------------------------------------------------ ZipCrypto (reading only)

    private static final int[] CRC_TABLE = new int[256];

    static {
        for (int n = 0; n < 256; n++) {
            int c = n;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1;
            CRC_TABLE[n] = c;
        }
    }

    /** The traditional PKWARE stream cipher (APPNOTE 6.1), decryption only - nothing is ever written with it. */
    public static final class ZipCryptoDecryptor implements Decryptor {
        private int k0 = 0x12345678, k1 = 0x23456789, k2 = 0x34567890;

        public ZipCryptoDecryptor(byte[] password) {
            for (byte b : password) update(b);
        }

        /**
         * Decrypts the 12-byte encryption header in place; true if its last byte is {@code checkByte} (the CRC's
         * high byte, or the time's with a data descriptor). A wrong password passes with a chance of 1 in 256 -
         * the CRC catches that at the end.
         */
        public boolean checkHeader(byte[] header, int checkByte) {
            decrypt(header, 0, ZIPCRYPTO_HEADER_LENGTH);
            return (header[ZIPCRYPTO_HEADER_LENGTH - 1] & 0xFF) == checkByte;
        }

        @Override
        public void decrypt(byte[] b, int off, int len) {
            for (int i = off, end = off + len; i < end; i++) {
                int t = (k2 | 2) & 0xFFFF;
                byte c = (byte) (b[i] ^ ((t * (t ^ 1)) >>> 8));
                b[i] = c;
                update(c);
            }
        }

        private void update(byte c) {
            k0 = CRC_TABLE[(k0 ^ c) & 0xFF] ^ (k0 >>> 8);
            k1 = (k1 + (k0 & 0xFF)) * 134775813 + 1;
            k2 = CRC_TABLE[(k2 ^ (k1 >>> 24)) & 0xFF] ^ (k2 >>> 8);
        }
    }
}
