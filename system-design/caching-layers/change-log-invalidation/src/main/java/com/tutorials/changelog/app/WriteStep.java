package com.tutorials.changelog.app;

/**
 * The points at which an app server can die while it handles a write.
 *
 * @author Animesh Kumar Dubey
 */
public enum WriteStep {
    /** The request arrived; nothing is committed. */
    REQUEST_RECEIVED,
    /** The row and its log record are committed; no cache key is deleted yet. */
    COMMITTED,
    /** One more cache key is deleted. */
    KEY_DELETED,
    /** Everything is done, but the client has no answer yet. */
    BEFORE_ANSWER
}
