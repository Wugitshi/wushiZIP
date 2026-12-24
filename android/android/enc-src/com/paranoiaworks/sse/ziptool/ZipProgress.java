package com.paranoiaworks.sse.ziptool;

/**
 * Progress and cancellation for a ZIP job. Called from the worker thread.
 *
 * @author Paranoia Works
 */
public interface ZipProgress {

    /** {@code n} more units of work are done (input bytes read when compressing, compressed bytes
     *  consumed when extracting). */
    void onBytes(long n);

    /** True when the user asked to stop; checked between buffers. */
    boolean isCancelled();

    /** Does nothing and never cancels. */
    ZipProgress NONE = new ZipProgress() {
        @Override
        public void onBytes(long n) { }

        @Override
        public boolean isCancelled() { return false; }
    };
}
