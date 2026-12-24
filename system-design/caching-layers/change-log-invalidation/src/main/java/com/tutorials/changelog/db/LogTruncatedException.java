package com.tutorials.changelog.db;

/**
 * The reader asked for a log position that was already removed. It cannot know which changes it
 * missed.
 *
 * @author Animesh Kumar Dubey
 */
public final class LogTruncatedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param wanted position asked for
     * @param first  oldest position still in the log
     */
    public LogTruncatedException(long wanted, long first) {
        super("position " + wanted + " was removed; the log starts at " + first);
    }
}
