package microservices.distributedtracing;

import java.util.HashMap;
import java.util.List;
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

    /**
     * Runnable demo of the Distributed Tracing lesson on a fake clock: a gateway span calls two
     * services, the span context travels in a W3C {@code traceparent} header, every service
     * exports its spans to one collector, and the spans are rebuilt into a tree with its critical
     * path. Also shows a malformed header (a new trace is started) and ending a span twice.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.distributedtracing.Tracer}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Distributed Tracing: Tracer ==");
        long[] now = {0};
        SpanCollector collector = new SpanCollector();
        IdGenerator ids = new SequentialIdGenerator();
        Tracer gateway = new Tracer("gateway", () -> now[0], ids, collector);
        Tracer orders = new Tracer("orders", () -> now[0], ids, collector);
        Tracer payments = new Tracer("payments", () -> now[0], ids, collector);

        Span root = gateway.startSpan("GET /checkout");
        // The only thing that crosses the process boundary is this header.
        Map<String, String> headers = Propagation.inject(root.context(), new HashMap<>());
        System.out.println("inject(root) -> " + headers);
        now[0] = 2;
        Span order = orders.startSpanFromHeaders("POST /orders", headers);
        now[0] = 5;
        Span pay = payments.startSpanFromHeaders("POST /pay", Propagation.inject(order.context(), new HashMap<>()));
        pay.setAttribute("amount_cents", "1999");
        now[0] = 25;
        pay.end();
        now[0] = 30;
        order.end();
        now[0] = 31;
        Span audit = orders.startSpanFromHeaders("audit", headers);
        now[0] = 33;
        audit.end();
        now[0] = 34;
        root.end();
        System.out.println("same trace everywhere -> root " + root.traceId() + ", orders " + order.traceId()
                + ", payments " + pay.traceId() + "; payments parent = " + pay.parentId() + " (orders span " + order.spanId() + ")");

        TraceTree tree = TraceTree.buildTrace(collector.trace(root.traceId()));
        System.out.println("trace tree ->");
        for (String line : tree.render()) {
            System.out.println("  " + line);
        }
        List<String> path = tree.criticalPath().stream()
                .map(n -> n.span().service() + ":" + n.span().name()).toList();
        // The critical path follows, at each level, the child that finished last: that is what the
        // parent was waiting for, so audit (ends at 33) beats the longer POST /orders (ends at 30).
        System.out.println("criticalPath() -> " + path);

        Span orphan = orders.startSpanFromHeaders("GET /stray", Map.of(Propagation.TRACEPARENT_HEADER, "not-a-traceparent"));
        System.out.println("malformed traceparent -> new trace " + orphan.traceId() + ", parent " + orphan.parentId());
        orphan.end();
        try {
            orphan.end();
        } catch (SpanEndedException e) {
            System.out.println("end() twice -> error: " + e.getMessage());
        }
    }
}
