package com.tutorials.architectures.tracing;

/**
 * The part of a trace that crosses a process boundary, in the W3C Trace Context format:
 * {@code traceparent: 00-<32 hex trace id>-<16 hex parent span id>-01}. Every RPC carries it,
 * so the spans that one checkout leaves in five services join into one tree.
 *
 * @param traceId 32 lower-case hex digits
 * @param spanId  16 lower-case hex digits: the span that makes the next call
 * @author Animesh Kumar Dubey
 */
public record TraceContext(String traceId, String spanId) {

    /** Validates. */
    public TraceContext {
        if (traceId == null || !traceId.matches("[0-9a-f]{32}") || traceId.matches("0{32}")) {
            throw new IllegalArgumentException("bad trace id " + traceId);
        }
        if (spanId == null || !spanId.matches("[0-9a-f]{16}") || spanId.matches("0{16}")) {
            throw new IllegalArgumentException("bad span id " + spanId);
        }
    }

    /**
     * Parses a {@code traceparent} header.
     *
     * @param header the header value, may be null
     * @return the context, or null if absent or malformed (the receiver then starts a new trace)
     */
    public static TraceContext parse(String header) {
        if (header == null) {
            return null;
        }
        String[] p = header.trim().split("-");
        if (p.length != 4 || !p[0].equals("00") || !p[3].matches("[0-9a-f]{2}")) {
            return null;
        }
        try {
            return new TraceContext(p[1], p[2]);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** @return the {@code traceparent} header value (sampled) */
    public String header() {
        return "00-" + traceId + "-" + spanId + "-01";
    }
}
