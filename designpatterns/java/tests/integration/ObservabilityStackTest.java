package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import microservices.correlationid.CorrelationId;
import microservices.correlationid.CorrelationMiddleware;
import microservices.correlationid.Handler;
import microservices.correlationid.Request;
import microservices.correlationid.Response;
import microservices.distributedtracing.Propagation;
import microservices.distributedtracing.SequentialIdGenerator;
import microservices.distributedtracing.Span;
import microservices.distributedtracing.SpanCollector;
import microservices.distributedtracing.TraceTree;
import microservices.distributedtracing.Tracer;
import microservices.logaggregation.Aggregator;
import microservices.logaggregation.LogLevel;
import microservices.logaggregation.LogQuery;
import microservices.logaggregation.LogRecord;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Correlation id + trace context + log aggregation across three in-process services: gateway ->
 * orders -> payments. Every service is wrapped by the correlation middleware, opens a span from the
 * incoming {@code traceparent} and logs through its request context into one aggregator (gateway
 * and payments write JSON, orders writes key=value).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ObservabilityStackTest {

    private final AtomicLong clock = new AtomicLong(1000);
    private final SpanCollector collector = new SpanCollector();
    private final Aggregator logs = new Aggregator();

    private Handler shop(boolean paymentDeclined) {
        SequentialIdGenerator ids = new SequentialIdGenerator();
        AtomicInteger cids = new AtomicInteger();
        Tracer payTracer = new Tracer("payments", clock::get, ids, collector);
        Tracer orderTracer = new Tracer("orders", clock::get, ids, collector);
        Tracer gwTracer = new Tracer("gateway", clock::get, ids, collector);

        Handler payments = middleware("payments", cids, CorrelationMiddleware.LogFormat.JSON).wrap((req, ctx) -> {
            Span span = payTracer.startSpanFromHeaders("POST /payments", req.headers());
            clock.addAndGet(30);
            if (paymentDeclined) {
                span.setStatus("ERROR");
                ctx.log("ERROR", "card declined", Map.of("trace_id", span.traceId()));
                span.end();
                return Response.of(402, "declined");
            }
            span.setStatus("OK");
            ctx.log("INFO", "payment captured", Map.of("trace_id", span.traceId(), "amount_cents", "1999"));
            span.end();
            return Response.of(200, "paid");
        });
        Handler orders = middleware("orders", cids, CorrelationMiddleware.LogFormat.KV).wrap((req, ctx) -> {
            Span span = orderTracer.startSpanFromHeaders("POST /orders", req.headers());
            clock.addAndGet(5);
            ctx.log("INFO", "creating order", Map.of("trace_id", span.traceId(), "order_id", "42"));
            Response paid = ctx.call(payments, new Request("POST", "/payments",
                    Propagation.inject(span.context(), new HashMap<>()), ""));
            clock.addAndGet(2);
            if (paid.status() != 200) {
                ctx.log("WARN", "order cancelled", Map.of("trace_id", span.traceId(), "order_id", "42"));
            }
            span.end();
            return Response.of(paid.status() == 200 ? 201 : 409, "");
        });
        return middleware("gateway", cids, CorrelationMiddleware.LogFormat.JSON).wrap((req, ctx) -> {
            Span span = gwTracer.startSpanFromHeaders("GET /checkout", req.headers());
            ctx.log("INFO", "request received", Map.of("trace_id", span.traceId(), "path", req.path()));
            clock.addAndGet(1);
            Response r = ctx.call(orders, new Request("POST", "/orders",
                    Propagation.inject(span.context(), new HashMap<>()), ""));
            clock.addAndGet(1);
            ctx.log("INFO", "request completed", Map.of("trace_id", span.traceId(), "status", String.valueOf(r.status())));
            span.end();
            return Response.of(r.status(), "");
        });
    }

    private CorrelationMiddleware middleware(String service, AtomicInteger cids, CorrelationMiddleware.LogFormat f) {
        return new CorrelationMiddleware(service, () -> "cid-" + cids.incrementAndGet(), clock::get, logs::ingest, f);
    }

    private static List<String> lines(List<LogRecord> records) {
        return records.stream().map(r -> r.timestampMs() + " " + r.service() + " " + r.level() + " " + r.message())
                .toList();
    }

    @Test
    void oneIdAndOneTraceFollowTheRequestThroughThreeServices() {
        Response r = shop(false).handle(new Request("GET", "/checkout"));
        assertEquals(201, r.status());
        String cid = r.header(CorrelationId.CORRELATION_HEADER);
        assertEquals("cid-1", cid); // generated once at the edge, reused downstream

        List<LogRecord> byCid = logs.query(LogQuery.all().withField("correlation_id", cid));
        assertEquals(List.of("1000 gateway INFO request received", "1006 orders INFO creating order",
                "1036 payments INFO payment captured", "1039 gateway INFO request completed"), lines(byCid));
        assertEquals(0, logs.droppedCount());

        // The logs carry the trace id too, so logs and traces can be joined.
        String traceId = collector.traceIds().get(0);
        assertEquals(1, collector.traceIds().size());
        assertEquals(byCid, logs.query(LogQuery.all().withField("trace_id", traceId)));

        TraceTree tree = TraceTree.buildTrace(collector.trace(traceId));
        assertEquals(List.of("gateway:GET /checkout 39ms", "  orders:POST /orders 37ms",
                "    payments:POST /payments 30ms"), tree.render());
        assertEquals(List.of("gateway", "orders", "payments"),
                tree.criticalPath().stream().map(n -> n.span().service()).toList());
    }

    @Test
    void clientSuppliedIdsAreContinuedAndRequestsStaySeparate() {
        Handler gateway = shop(false);
        String clientTrace = "4bf92f3577b34da6a3ce929d0e0e4736";
        gateway.handle(new Request("GET", "/checkout", Map.of("x-correlation-id", "client-7",
                "traceparent", "00-" + clientTrace + "-00f067aa0ba902b7-01"), ""));
        gateway.handle(new Request("GET", "/checkout"));
        assertEquals(List.of(clientTrace, "0".repeat(31) + "1"), collector.traceIds());
        TraceTree tree = TraceTree.buildTrace(collector.trace(clientTrace));
        assertEquals("00f067aa0ba902b7", tree.roots().get(0).span().parentId());
        assertEquals(4, logs.query(LogQuery.all().withField("correlation_id", "client-7")).size());
        assertEquals(4, logs.query(LogQuery.all().withField("correlation_id", "cid-1")).size());
    }

    @Test
    void aDeclinedPaymentIsFoundByLevelAndMarkedInTheTrace() {
        Response r = shop(true).handle(new Request("GET", "/checkout",
                Map.of(CorrelationId.CORRELATION_HEADER, "bad id with spaces"), ""));
        assertEquals(409, r.status());
        String cid = r.header(CorrelationId.CORRELATION_HEADER);
        LogQuery mine = LogQuery.all().withField("correlation_id", cid);
        assertEquals(List.of("1000 gateway WARN invalid correlation id replaced", "1036 payments ERROR card declined",
                "1038 orders WARN order cancelled"), lines(logs.query(mine.withMinLevel(LogLevel.WARN))));
        Map<LogLevel, Long> counts = logs.countByLevel(mine);
        assertEquals(1L, counts.get(LogLevel.ERROR));
        assertEquals(2L, counts.get(LogLevel.WARN));
        List<String> rendered = TraceTree.buildTrace(collector.trace(collector.traceIds().get(0))).render();
        assertEquals("    payments:POST /payments 30ms ERROR", rendered.get(rendered.size() - 1));
    }
}
