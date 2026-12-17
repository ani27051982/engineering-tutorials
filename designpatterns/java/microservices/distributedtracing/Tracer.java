package microservices.distributedtracing;

import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Starts spans for one service. Time and ids are injected so traces are
 * deterministic in tests.
 *
 * @author Animesh Kumar Dubey
 */
public final class Tracer {

    private final String service;
    private final LongSupplier clock;
    private final IdGenerator ids;
    private final SpanCollector collector;

    /**
     * Creates a tracer.
     *
     * @param service the service name recorded on every span
     * @param clock milliseconds
     * @param ids trace and span id source
     * @param collector where finished, sampled spans go
     */
    public Tracer(String service, LongSupplier clock, IdGenerator ids, SpanCollector collector) {
        this.service = service;
        this.clock = clock;
        this.ids = ids;
        this.collector = collector;
    }

    /**
     * Starts a child of {@code parent}, or the root of a new sampled trace when {@code parent} is null.
     *
     * @param name operation name
     * @param parent the parent context, or {@code null}
     * @return the started span
     */
    public Span startSpan(String name, SpanContext parent) {
        String traceId;
        String parentId;
        boolean sampled;
        if (parent == null) {
            traceId = ids.nextTraceId(); // drawn before the span id, as the contract says
            parentId = null;
            sampled = true;
        } else {
            traceId = parent.traceId();
            parentId = parent.spanId();
            sampled = parent.sampled();
        }
        return new Span(new SpanContext(traceId, ids.nextSpanId(), sampled), parentId, name, service, clock,
                collector);
    }

    /**
     * Starts the root span of a new trace.
     *
     * @param name operation name
     * @return the started span
     */
    public Span startSpan(String name) {
        return startSpan(name, null);
    }

    /**
     * Continues the trace in {@code headers}; a missing or invalid {@code traceparent} starts a new
     * trace. Never throws for a bad header: a broken caller must not break this service.
     *
     * @param name operation name
     * @param headers incoming request headers
     * @return the started span
     */
    public Span startSpanFromHeaders(String name, Map<String, String> headers) {
        return startSpan(name, Propagation.extract(headers).orElse(null));
    }
}
