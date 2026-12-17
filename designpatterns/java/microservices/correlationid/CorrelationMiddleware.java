package microservices.correlationid;

import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Wraps a service's handler so every request has one correlation id end to end. For each request it
 * <ol>
 *   <li>reads {@value CorrelationId#CORRELATION_HEADER} and keeps it if valid, otherwise makes a new
 *       id (logging a WARN when a bad value was replaced; the bad value itself is never logged);</li>
 *   <li>hands the handler a {@link RequestContext} that adds the id to every log line and every
 *       downstream request;</li>
 *   <li>echoes the id in the response, replacing whatever the handler set.</li>
 * </ol>
 * Log lines use the layout of the log aggregation lesson: {@code ts}, {@code level}, {@code msg},
 * then the fields sorted by key, as {@code key=value} text or a JSON object.
 *
 * @author Animesh Kumar Dubey
 */
public final class CorrelationMiddleware {

    /** The two log line formats. */
    public enum LogFormat {
        /** {@code ts=.. level=.. msg=..} */
        KV,
        /** {@code {"ts":..,"level":..,"msg":..}} */
        JSON
    }

    private final String service;
    private final Supplier<String> idGenerator;
    private final LongSupplier clock;
    private final BiConsumer<String, String> sink;
    private final LogFormat format;

    /**
     * Creates the middleware for one service.
     *
     * @param service name passed to the sink with every line
     * @param idGenerator makes a new id when none (or a bad one) arrives
     * @param clock milliseconds for each line's {@code ts}
     * @param sink receives {@code (service, line)}
     * @param format line format
     */
    public CorrelationMiddleware(String service, Supplier<String> idGenerator, LongSupplier clock,
            BiConsumer<String, String> sink, LogFormat format) {
        this.service = service;
        this.idGenerator = idGenerator;
        this.clock = clock;
        this.sink = sink;
        this.format = format;
    }

    /**
     * Creates the middleware with key=value log lines.
     *
     * @param service name passed to the sink with every line
     * @param idGenerator makes a new id when none (or a bad one) arrives
     * @param clock milliseconds for each line's {@code ts}
     * @param sink receives {@code (service, line)}
     */
    public CorrelationMiddleware(String service, Supplier<String> idGenerator, LongSupplier clock,
            BiConsumer<String, String> sink) {
        this(service, idGenerator, clock, sink, LogFormat.KV);
    }

    /**
     * Turns a context-aware handler into a plain {@link Handler}.
     *
     * @param handler the service's code
     * @return the wrapped service
     */
    public Handler wrap(ContextHandler handler) {
        return request -> {
            String incoming = request.header(CorrelationId.CORRELATION_HEADER);
            boolean valid = CorrelationId.isValidCorrelationId(incoming);
            String id = valid ? incoming : idGenerator.get();
            RequestContext context = new RequestContext(id, service, this::emit);
            if (incoming != null && !valid) {
                context.log("WARN", "invalid correlation id replaced");
            }
            // The handler sees the id in its own headers too, exactly once.
            Response response = handler.handle(context.outgoing(request), context);
            return response.withHeader(CorrelationId.CORRELATION_HEADER, id);
        };
    }

    private void emit(String level, String message, Map<String, String> fields) {
        sink.accept(service, formatLogLine(format, clock.getAsLong(), level, message, fields));
    }

    /**
     * One log line: {@code ts}, {@code level}, {@code msg}, then the fields sorted by key.
     *
     * @param format KV or JSON
     * @param ts milliseconds
     * @param level level name
     * @param message the message
     * @param fields fields
     * @return the line
     */
    public static String formatLogLine(LogFormat format, long ts, String level, String message,
            Map<String, String> fields) {
        Map<String, String> sorted = new TreeMap<>(fields);
        StringBuilder out = new StringBuilder();
        if (format == LogFormat.JSON) {
            out.append("{\"ts\":").append(ts).append(",\"level\":").append(jsonString(level))
                    .append(",\"msg\":").append(jsonString(message));
            sorted.forEach((k, v) -> out.append(',').append(jsonString(k)).append(':').append(jsonString(v)));
            return out.append('}').toString();
        }
        out.append("ts=").append(ts).append(" level=").append(level).append(" msg=").append(kvValue(message));
        sorted.forEach((k, v) -> out.append(' ').append(k).append('=').append(kvValue(v)));
        return out.toString();
    }

    private static String jsonString(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append("\\u%04x".formatted((int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    private static String kvValue(String text) {
        boolean needsQuotes = text.isEmpty();
        for (char c : text.toCharArray()) {
            if (" \"=\\\n".indexOf(c) >= 0) {
                needsQuotes = true;
            }
        }
        if (!needsQuotes) {
            return text;
        }
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }
}
