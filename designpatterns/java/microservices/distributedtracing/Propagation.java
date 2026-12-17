package microservices.distributedtracing;

import java.util.Iterator;
import java.util.Map;
import java.util.Optional;

/**
 * W3C trace-context propagation: the {@code traceparent} header
 * {@code 00-<32 hex trace id>-<16 hex span id>-<2 hex flags>}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Propagation {

    /** Name of the header (looked up case-insensitively). */
    public static final String TRACEPARENT_HEADER = "traceparent";

    private static final String ZERO_TRACE = "0".repeat(32);
    private static final String ZERO_SPAN = "0".repeat(16);

    private Propagation() {
    }

    /**
     * Formats a context; the flags are {@code 01} when sampled, {@code 00} otherwise.
     *
     * @param context the context
     * @return the header value
     */
    public static String formatTraceparent(SpanContext context) {
        return "00-" + context.traceId() + "-" + context.spanId() + "-" + (context.sampled() ? "01" : "00");
    }

    /**
     * Parses a version-00 header. Strict on purpose: upper-case hex, all-zero ids, unknown versions
     * and surrounding whitespace are rejected, so a garbled header starts a fresh trace instead of
     * gluing unrelated requests together.
     *
     * @param text the header value
     * @return the context, or empty when the header is invalid
     */
    public static Optional<SpanContext> parseTraceparent(String text) {
        if (text == null || text.length() != 55) {
            return Optional.empty();
        }
        String[] parts = text.split("-", -1);
        if (parts.length != 4 || parts[0].length() != 2 || parts[1].length() != 32 || parts[2].length() != 16
                || parts[3].length() != 2) {
            return Optional.empty();
        }
        for (String part : parts) {
            if (!isLowerHex(part)) {
                return Optional.empty();
            }
        }
        if (!parts[0].equals("00") || parts[1].equals(ZERO_TRACE) || parts[2].equals(ZERO_SPAN)) {
            return Optional.empty();
        }
        boolean sampled = (Integer.parseInt(parts[3], 16) & 0x01) == 1;
        return Optional.of(new SpanContext(parts[1], parts[2], sampled));
    }

    private static boolean isLowerHex(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Writes {@code traceparent} into a mutable header map, removing differently-cased copies so the
     * receiver sees exactly one value.
     *
     * @param context the context to propagate
     * @param headers a mutable map
     * @return the same map
     */
    public static Map<String, String> inject(SpanContext context, Map<String, String> headers) {
        Iterator<String> keys = headers.keySet().iterator();
        while (keys.hasNext()) {
            if (keys.next().equalsIgnoreCase(TRACEPARENT_HEADER)) {
                keys.remove();
            }
        }
        headers.put(TRACEPARENT_HEADER, formatTraceparent(context));
        return headers;
    }

    /**
     * Reads {@code traceparent}; header names are case-insensitive.
     *
     * @param headers request headers
     * @return the context, or empty when the header is missing or invalid
     */
    public static Optional<SpanContext> extract(Map<String, String> headers) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase(TRACEPARENT_HEADER)) {
                return parseTraceparent(e.getValue());
            }
        }
        return Optional.empty();
    }
}
