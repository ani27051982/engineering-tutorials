package microservices.distributedtracing;

import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * A span in progress. Create it with {@link Tracer#startSpan(String,
 * SpanContext)}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Span {

    private final SpanContext context;
    private final String parentId;
    private final String name;
    private final String service;
    private final LongSupplier clock;
    private final SpanCollector collector;
    private final long startMs;
    private final Map<String, String> attributes = new TreeMap<>();
    private SpanStatus status = SpanStatus.UNSET;
    private Long endMs;

    Span(SpanContext context, String parentId, String name, String service, LongSupplier clock,
            SpanCollector collector) {
        this.context = context;
        this.parentId = parentId;
        this.name = name;
        this.service = service;
        this.clock = clock;
        this.collector = collector;
        this.startMs = clock.getAsLong();
    }

    /**
     * What to propagate to a child span or to another service.
     *
     * @return the context
     */
    public SpanContext context() {
        return context;
    }

    /**
     * The trace this span belongs to.
     *
     * @return the trace id
     */
    public String traceId() {
        return context.traceId();
    }

    /**
     * This span's own id.
     *
     * @return the span id
     */
    public String spanId() {
        return context.spanId();
    }

    /**
     * The parent span's id.
     *
     * @return the parent id, or {@code null} for a root span
     */
    public String parentId() {
        return parentId;
    }

    /**
     * Operation name.
     *
     * @return the name
     */
    public String name() {
        return name;
    }

    /**
     * Start time.
     *
     * @return milliseconds from the tracer's clock
     */
    public long startMs() {
        return startMs;
    }

    /**
     * Current status.
     *
     * @return the status
     */
    public synchronized SpanStatus status() {
        return status;
    }

    private void checkOpen() {
        if (endMs != null) {
            throw new SpanEndedException(name);
        }
    }

    /**
     * Attaches {@code key=value}, replacing an earlier value.
     *
     * @param key attribute key
     * @param value attribute value
     * @throws SpanEndedException if the span has ended
     */
    public synchronized void setAttribute(String key, String value) {
        checkOpen();
        attributes.put(key, value);
    }

    /**
     * Sets the outcome.
     *
     * @param newStatus the status
     * @throws SpanEndedException if the span has ended
     */
    public synchronized void setStatus(SpanStatus newStatus) {
        checkOpen();
        status = newStatus;
    }

    /**
     * Sets the outcome by name ({@code UNSET}, {@code OK} or {@code ERROR}).
     *
     * @param newStatus the status name
     * @throws IllegalArgumentException for any other name
     * @throws SpanEndedException if the span has ended
     */
    public void setStatus(String newStatus) {
        setStatus(SpanStatus.valueOf(newStatus));
    }

    /**
     * Finishes the span and exports it, unless the trace is not sampled. An unsampled span still
     * exists and still propagates its context, so downstream services make the same decision; it
     * is just never stored.
     *
     * @return the finished span
     * @throws SpanEndedException if the span has already ended
     */
    public synchronized SpanData end() {
        checkOpen();
        endMs = clock.getAsLong();
        SpanData data = new SpanData(context.traceId(), context.spanId(), parentId, name, service, startMs, endMs,
                status, attributes);
        if (context.sampled()) {
            collector.export(data);
        }
        return data;
    }
}
