package com.tutorials.payments.idempotency;

/**
 * The outcome of an idempotent call.
 *
 * @param value    the result: freshly computed, or the stored one
 * @param replayed true if the stored result of an earlier call with the same key was returned
 * @param <T>      result type
 *
 * @author Animesh Kumar Dubey
 */
public record IdempotentResult<T>(T value, boolean replayed) {
}
