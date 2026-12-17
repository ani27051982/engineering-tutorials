package com.tutorials.writepolicies.db;

/**
 * A result plus the time it took, in microseconds. Operations add these costs up instead
 * of sleeping, so the same code runs on a virtual clock (tests, simulation) and, through a
 * runner that sleeps, against the real HTTP server.
 *
 * @param value  the result
 * @param micros how long the call took
 * @param <T>    result type
 * @author Animesh Kumar Dubey
 */
public record Timed<T>(T value, long micros) {
}
