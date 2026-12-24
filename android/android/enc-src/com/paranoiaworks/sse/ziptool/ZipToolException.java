package com.paranoiaworks.sse.ziptool;

import java.io.IOException;

/**
 * A failure of the standalone ZIP tool, with a {@link Kind} the UI turns into a localized message.
 * {@link #getDetail()} carries the variable part (a file name, a size) where there is one.
 *
 * @author Paranoia Works
 */
public class ZipToolException extends IOException {

    private static final long serialVersionUID = 1L;

    public enum Kind {
        /** No end-of-central-directory record: not a ZIP, or cut short. */
        NOT_ZIP,
        /** A multi-part ("spanned"/"split") archive. */
        SPLIT_ARCHIVE,
        /** The central directory or a local header is inconsistent. */
        CORRUPT,
        /** Entries share or overlap their data (malformed, or a zip bomb). */
        OVERLAPPING_ENTRIES,
        /** The source cannot be read at arbitrary positions. */
        NOT_SEEKABLE,
        /** Nothing in the archive can be extracted (see the skip list). */
        NOTHING_TO_EXTRACT,
        /** Not enough free space for the declared uncompressed size. */
        NO_SPACE,
        /** An input file changed size while it was being compressed. */
        SOURCE_CHANGED,
        /** An input folder could not be listed or a file could not be opened. */
        SOURCE_UNREADABLE,
        /** An output folder or file could not be created. */
        CANNOT_CREATE,
        /** An output path is longer than the file system takes ({@link ZipExtractor} skips that entry and goes on). */
        PATH_TOO_LONG,
        /** An entry name is too long for a ZIP (more than 65535 bytes). */
        NAME_TOO_LONG,
        /** The archive would need ZIP64 where the writer could not reserve it in advance. */
        ZIP64_REQUIRED,
        /** Cancelled by the user. */
        CANCELLED,

        // ---- one entry, the rest of the archive is fine
        /** The entry is password-protected and no password was given, or its encryption is not supported. */
        ENTRY_ENCRYPTED,
        /** The password does not open the entry (its verifier or check byte does not match). */
        ENTRY_WRONG_PASSWORD,
        /** An AES entry's authentication code does not match: the wrong password, or damaged data. */
        ENTRY_AUTH_FAILED,
        /** The entry uses a compression method this tool does not decode. */
        ENTRY_UNSUPPORTED_METHOD,
        /** The decoded data does not match the stored CRC-32. */
        ENTRY_CRC_MISMATCH,
        /** The decoded data is longer or shorter than the stored size. */
        ENTRY_SIZE_MISMATCH,
        /** The compressed data ends before the stream does. */
        ENTRY_TRUNCATED,
        /** The compressed data cannot be decoded. */
        ENTRY_DATA_ERROR
    }

    /** True for the kinds that concern one entry only (the archive itself is readable). */
    public boolean isEntryProblem() {
        return kind.name().startsWith("ENTRY_");
    }

    private final Kind kind;
    private final String detail;

    public ZipToolException(Kind kind) {
        this(kind, null, null);
    }

    public ZipToolException(Kind kind, String detail) {
        this(kind, detail, null);
    }

    public ZipToolException(Kind kind, String detail, Throwable cause) {
        super(kind + (detail != null ? ": " + detail : ""), cause);
        this.kind = kind;
        this.detail = detail;
    }

    public Kind getKind() {
        return kind;
    }

    /** The variable part of the message (a name, a size), or null. */
    public String getDetail() {
        return detail;
    }
}
