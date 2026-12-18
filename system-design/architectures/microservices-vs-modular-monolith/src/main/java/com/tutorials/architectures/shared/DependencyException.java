package com.tutorials.architectures.shared;

/**
 * A call to another module, service or external system did not produce an answer the caller
 * can use. Module code sees the same exception whether the callee is in the same process
 * (the monolith: only the external payment provider can fail this way) or behind a network
 * hop (the microservices: every call can).
 *
 * @author Animesh Kumar Dubey
 */
public final class DependencyException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** What went wrong. */
    public enum Kind {
        /** No answer within the deadline; the callee may or may not have done the work. */
        TIMEOUT,
        /** Refused or unreachable (connection refused, 503, no healthy instance). */
        UNAVAILABLE,
        /** The callee answered that the request is invalid (4xx): retrying will not help. */
        REJECTED
    }

    private final String dependency;
    private final Kind kind;

    /**
     * Creates the exception.
     *
     * @param dependency who was called, for example {@code payments} or {@code psp}
     * @param kind       what went wrong
     * @param message    details
     */
    public DependencyException(String dependency, Kind kind, String message) {
        super(dependency + " " + kind.name().toLowerCase(java.util.Locale.ROOT) + ": " + message);
        this.dependency = dependency;
        this.kind = kind;
    }

    /** @return the dependency */
    public String dependency() {
        return dependency;
    }

    /** @return the kind */
    public Kind kind() {
        return kind;
    }
}
