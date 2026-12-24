package com.paranoiaworks.sse.ziptool;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Entry names of archives from anywhere: decoding (UTF-8 or a legacy code page) and turning them into
 * safe relative paths.
 *
 * @author Paranoia Works
 */
public final class ZipNames {

    private ZipNames() { }

    /** Decodes names stored without the UTF-8 flag that are not valid UTF-8. */
    public interface LegacyDecoder {
        String decode(byte[] raw);

        /** The code page's name, for the report (e.g. "CP852"). */
        String getName();
    }

    /** Code page 437 - the ZIP specification's default for names without the UTF-8 flag. */
    public static final LegacyDecoder CP437 = new LegacyDecoder() {
        @Override
        public String decode(byte[] raw) {
            StringBuilder sb = new StringBuilder(raw.length);
            for (byte b : raw) {
                int c = b & 0xFF;
                sb.append(c < 0x80 ? (char) c : CP437_HIGH.charAt(c - 0x80));
            }
            return sb.toString();
        }

        @Override
        public String getName() {
            return "CP437";
        }
    };

    /** 0x80..0xFF of code page 437. */
    static final String CP437_HIGH =
            "ÇüéâäàåçêëèïîìÄÅ"
          + "ÉæÆôöòûùÿÖÜ¢£¥₧ƒ"
          + "áíóúñÑªº¿⌐¬½¼¡«»"
          + "░▒▓│┤╡╢╖╕╣║╗╝╜╛┐"
          + "└┴┬├─┼╞╟╚╔╩╦╠═╬╧"
          + "╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀"
          + "αßΓπΣσµτΦΘΩδ∞φε∩"
          + "≡±≥≤⌠⌡÷≈°∙·√ⁿ²■ ";

    /** A decoder for a Java charset (replacement characters for bytes it cannot map). */
    public static LegacyDecoder forCharset(final Charset cs, final String displayName) {
        return new LegacyDecoder() {
            @Override
            public String decode(byte[] raw) {
                return new String(raw, cs);
            }

            @Override
            public String getName() {
                return displayName;
            }
        };
    }

    /**
     * The OEM code page Windows (and with it Windows Explorer and 7-Zip) uses for ZIP names in this
     * language - the most likely encoding of a name that is not UTF-8. Falls back to CP437.
     */
    public static LegacyDecoder legacyDecoderFor(Locale locale) {
        String lang = locale != null ? locale.getLanguage() : "";
        String country = locale != null ? locale.getCountry() : "";
        String[] candidates;
        String display;
        if (in(lang, "cs", "sk", "pl", "hu", "sl", "hr", "bs", "ro", "sq")) {
            candidates = new String[]{"IBM852", "Cp852"}; display = "CP852";
        } else if (in(lang, "ru", "uk", "be", "bg", "mk", "sr", "kk")) {
            candidates = new String[]{"IBM866", "Cp866"}; display = "CP866";
        } else if (in(lang, "el")) {
            candidates = new String[]{"x-IBM737", "IBM737", "Cp737"}; display = "CP737";
        } else if (in(lang, "tr", "az")) {
            candidates = new String[]{"IBM857", "Cp857"}; display = "CP857";
        } else if (in(lang, "he", "iw")) {
            candidates = new String[]{"IBM862", "Cp862"}; display = "CP862";
        } else if (in(lang, "ar", "fa", "ur")) {
            candidates = new String[]{"x-IBM720", "IBM720", "Cp720", "IBM864"}; display = "CP720";
        } else if (in(lang, "ja")) {
            candidates = new String[]{"windows-31j", "MS932", "Shift_JIS"}; display = "Shift_JIS";
        } else if (in(lang, "zh")) {
            if (in(country, "TW", "HK", "MO")) {
                candidates = new String[]{"x-windows-950", "MS950", "Big5"}; display = "Big5";
            } else {
                candidates = new String[]{"GBK", "x-mswin-936", "GB18030"}; display = "GBK";
            }
        } else if (in(lang, "ko")) {
            candidates = new String[]{"x-windows-949", "MS949", "EUC-KR"}; display = "CP949";
        } else if (in(lang, "th")) {
            candidates = new String[]{"x-IBM874", "windows-874", "TIS-620"}; display = "CP874";
        } else if (in(lang, "vi")) {
            candidates = new String[]{"windows-1258", "Cp1258"}; display = "CP1258";
        } else if (in(lang, "en", "")) {
            candidates = new String[]{"IBM437", "Cp437"}; display = "CP437";
        } else {
            candidates = new String[]{"IBM850", "Cp850"}; display = "CP850";
        }
        for (String name : candidates) {
            try {
                if (Charset.isSupported(name)) return forCharset(Charset.forName(name), display);
            } catch (RuntimeException ignored) {
                // illegal or unsupported on this runtime: next
            }
        }
        return CP437;
    }

    private static boolean in(String value, String... options) {
        for (String o : options) if (o.equalsIgnoreCase(value)) return true;
        return false;
    }

    /** Strict UTF-8 check (no malformed or unmappable sequences). */
    public static boolean isValidUtf8(byte[] raw) {
        int i = 0;
        while (i < raw.length && raw[i] >= 0) i++;
        if (i == raw.length) return true;               // ASCII - most names - needs no decoder
        CharsetDecoder d = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            CharBuffer unused = d.decode(ByteBuffer.wrap(raw));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    /**
     * The entry's name: UTF-8 when flagged; else the Info-ZIP Unicode Path field (checked against the
     * name's CRC); else UTF-8 when the bytes are valid UTF-8 (macOS and Linux tools write UTF-8 without
     * the flag); else {@code legacy}. {@code usedLegacy[0]} is set when the legacy code page was needed.
     */
    public static String decode(ZipReader.Entry e, LegacyDecoder legacy, boolean[] usedLegacy) {
        byte[] raw = e.rawName;
        if (e.hasUtf8Flag()) return new String(raw, StandardCharsets.UTF_8);
        if (e.unicodePath != null) return e.unicodePath;
        if (isValidUtf8(raw)) return new String(raw, StandardCharsets.UTF_8);
        if (usedLegacy != null) usedLegacy[0] = true;
        return (legacy != null ? legacy : CP437).decode(raw);
    }

    /** A name split into safe path components. */
    public static final class SafePath {
        /** Components to use; empty when nothing usable is left. */
        public final List<String> components;
        /** The name tried to leave the target folder ('..'): the entry must be skipped. */
        public final boolean unsafe;
        /** Something had to be changed (invalid characters, an absolute path, a drive letter...). */
        public final boolean changed;

        SafePath(List<String> components, boolean unsafe, boolean changed) {
            this.components = components;
            this.unsafe = unsafe;
            this.changed = changed;
        }
    }

    /**
     * Splits {@code name} into components a file system on any Android storage accepts: no '..'
     * (unsafe), no absolute paths or drive letters, no '.' or empty components, no characters that
     * FAT/exFAT or Windows refuse, no trailing dots or spaces, at most 255 bytes per component, NFC.
     * {@code backslashIsSeparator}: the archive was made on MS-DOS/Windows, where '\' separates.
     */
    public static SafePath sanitize(String name, boolean backslashIsSeparator) {
        String n = backslashIsSeparator ? name.replace('\\', '/') : name;
        boolean changed = false;
        if (n.length() >= 3 && n.charAt(1) == ':' && n.charAt(2) == '/' && isAsciiLetter(n.charAt(0))) {
            n = n.substring(2);                 // "C:/..." ("C:\" once '\' became '/'); "a:b.txt" is just a name
            changed = true;
        }
        if (n.startsWith("/")) changed = true;
        String[] parts = n.split("/", -1);
        List<String> out = new ArrayList<String>(parts.length);
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.length() == 0) continue;               // leading '/', '//' and the trailing '/' of a folder
            if (part.equals(".")) {
                changed = true;
                continue;
            }
            if (part.equals("..")) return new SafePath(Collections.<String>emptyList(), true, true);
            String nfc = nfc(part);
            String s = cleanComponent(nfc);
            if (!s.equals(nfc)) changed = true;
            out.add(s);
        }
        return new SafePath(out, false, changed);
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    /** One path component made safe (see {@link #sanitize}). Never empty. */
    public static String sanitizeComponent(String component) {
        return cleanComponent(nfc(component));
    }

    /** NFC. ASCII - most names - is NFC already and skips the normalizer. */
    private static String nfc(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) >= 0x80) return Normalizer.normalize(s, Normalizer.Form.NFC);
        }
        return s;
    }

    /** {@link #sanitizeComponent} of a component that is in NFC already. */
    private static String cleanComponent(String c) {
        StringBuilder sb = new StringBuilder(c.length());
        for (int i = 0; i < c.length(); ) {
            int cp = c.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 0x20 || cp == 0x7F || "\"*:<>?|\\/".indexOf(cp) >= 0) sb.append('_');
            else sb.appendCodePoint(cp);
        }
        int end = sb.length();
        while (end > 0 && (sb.charAt(end - 1) == ' ' || sb.charAt(end - 1) == '.')) end--;
        String s = sb.substring(0, end);
        if (s.length() == 0) s = "_";
        return limitUtf8(s, 255);
    }

    /** UTF-8 length of {@code s} (an unpaired surrogate counts 3). */
    static int utf8Length(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x80) n++;
            else if (c < 0x800) n += 2;
            else if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                n += 4;
                i++;
            } else n += 3;
        }
        return n;
    }

    /** Shortens to at most {@code maxBytes} UTF-8 bytes, keeping a short extension. */
    static String limitUtf8(String s, int maxBytes) {
        if (s.length() <= maxBytes / 3) return s;       // a char takes at most 3 bytes (a surrogate pair 4)
        if (s.getBytes(StandardCharsets.UTF_8).length <= maxBytes) return s;
        String ext = "";
        int dot = s.lastIndexOf('.');
        if (dot > 0 && s.length() - dot <= 16) {
            ext = s.substring(dot);
            s = s.substring(0, dot);
        }
        int budget = maxBytes - ext.getBytes(StandardCharsets.UTF_8).length;
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int len = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (used + len > budget) break;
            sb.appendCodePoint(cp);
            used += len;
            i += Character.charCount(cp);
        }
        return sb.toString() + ext;
    }

    /** {@code name_(n)} for folders and names without an extension, {@code base_(n).ext} otherwise -
     *  the File Encryptor's own convention for names that are taken. */
    public static String numbered(String name, boolean directory, int n) {
        String suffix = "_(" + n + ")";
        int dot = name.lastIndexOf('.');
        if (directory || dot <= 0) return limitUtf8Keep(name, suffix, "");
        return limitUtf8Keep(name.substring(0, dot), suffix, name.substring(dot));
    }

    private static String limitUtf8Keep(String base, String suffix, String ext) {
        String s = base + suffix + ext;
        if (s.getBytes(StandardCharsets.UTF_8).length <= 255) return s;
        int budget = 255 - suffix.getBytes(StandardCharsets.UTF_8).length - ext.getBytes(StandardCharsets.UTF_8).length;
        return limitUtf8(base, Math.max(1, budget)) + suffix + ext;
    }

    /** Mac metadata that only a Mac can use: the __MACOSX folder and AppleDouble "._" files. */
    public static boolean isMacMetadata(List<String> components) {
        if (components.isEmpty()) return false;
        if (components.get(0).equals("__MACOSX")) return true;
        return components.get(components.size() - 1).startsWith("._");
    }

    /** Case-insensitive key for collision checks (FAT/exFAT and Android's shared storage ignore case). */
    static String key(String path) {
        return path.toLowerCase(Locale.ROOT);
    }
}
