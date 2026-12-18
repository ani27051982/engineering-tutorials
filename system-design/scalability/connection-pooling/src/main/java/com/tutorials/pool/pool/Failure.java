// Author: Animesh Kumar Dubey
package com.tutorials.pool.pool;

/**
 * Why a borrow failed.
 *
 * @author Animesh Kumar Dubey
 */
public enum Failure {
    /** Waited {@code acquireTimeoutMicros} and no connection freed up. */
    TIMEOUT,
    /** Fail-fast pool ({@code acquireTimeoutMicros = 0}) and nothing was idle. */
    REJECTED,
    /** The pool is closed. */
    CLOSED
}
