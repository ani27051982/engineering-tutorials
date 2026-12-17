package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import microservices.correlationid.CorrelationId;
import microservices.correlationid.CorrelationMiddleware;
import microservices.correlationid.Handler;
import microservices.correlationid.Request;
import microservices.correlationid.RequestContext;
import microservices.correlationid.Response;
import microservices.distributedtracing.SequentialIdGenerator;
import microservices.distributedtracing.Span;
import microservices.distributedtracing.SpanCollector;
import microservices.distributedtracing.TraceTree;
import microservices.distributedtracing.Tracer;
import microservices.logaggregation.Aggregator;
import microservices.logaggregation.LogQuery;
import microservices.logaggregation.LogRecord;
import microservices.saga.SagaOrchestrator;
import microservices.saga.SagaResult;
import microservices.saga.SagaStatus;
import microservices.saga.SagaStep;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * An order saga that is traced, correlated and logged: every step and every compensation gets a
 * child span of the request span and a log line with the correlation id, so a failed saga can be
 * investigated from the aggregated logs or from the trace tree.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SagaObservabilityTest {

    private final AtomicLong clock = new AtomicLong();
    private final SpanCollector collector = new SpanCollector();
    private final Aggregator logs = new Aggregator();
    private final Tracer tracer = new Tracer("orders", clock::get, new SequentialIdGenerator(), collector);
    private final AtomicInteger stock = new AtomicInteger(5);

    private Runnable traced(String name, Span parent, RequestContext ctx, Runnable work) {
        return () -> {
            Span span = tracer.startSpan(name, parent.context());
            clock.addAndGet(10);
            try {
                work.run();
            } catch (RuntimeException e) {
                span.setStatus("ERROR");
                ctx.log("ERROR", name + " failed", Map.of("reason", e.getMessage()));
                throw e;
            } finally {
                span.end();
            }
            ctx.log("INFO", name + " done");
        };
    }

    private Response placeOrder(Request req, RequestContext ctx) {
        Span root = tracer.startSpanFromHeaders("place_order", req.headers());
        SagaResult result = new SagaOrchestrator(List.of(
                SagaStep.of("reserve_stock", traced("reserve_stock", root, ctx, stock::decrementAndGet),
                        traced("undo reserve_stock", root, ctx, stock::incrementAndGet)),
                SagaStep.of("charge_card", traced("charge_card", root, ctx, () -> {
                    throw new IllegalStateException("card declined");
                }), () -> { }))).run();
        boolean ok = result.status() == SagaStatus.COMPLETED;
        root.setStatus(ok ? "OK" : "ERROR");
        ctx.log(ok ? "INFO" : "WARN", "saga " + result.status(), Map.of("log", String.join(",", result.log())));
        root.end();
        return Response.of(ok ? 201 : 409, "");
    }

    @Test
    void failedSagaShowsCompensationInLogsAndTrace() {
        Handler service = new CorrelationMiddleware("orders", () -> "cid-1", clock::get, logs::ingest)
                .wrap(this::placeOrder);
        Response r = service.handle(new Request("POST", "/orders",
                Map.of(CorrelationId.CORRELATION_HEADER, "order-req-9"), ""));

        assertEquals(409, r.status());
        assertEquals(5, stock.get());
        LogQuery mine = LogQuery.all().withField("correlation_id", "order-req-9");
        assertEquals(List.of("reserve_stock done", "charge_card failed", "undo reserve_stock done",
                "saga COMPENSATED"), logs.query(mine).stream().map(LogRecord::message).toList());
        assertEquals("card declined", logs.query(LogQuery.all().withMinLevel("ERROR")).get(0).fields().get("reason"));
        List<LogRecord> warnings = logs.query(mine.withMinLevel("WARN"));
        assertEquals("do:reserve_stock,fail:charge_card,undo:reserve_stock",
                warnings.get(warnings.size() - 1).fields().get("log"));

        TraceTree tree = TraceTree.buildTrace(collector.trace(collector.traceIds().get(0)));
        assertEquals(List.of("orders:place_order 30ms ERROR", "  orders:reserve_stock 10ms",
                "  orders:charge_card 10ms ERROR", "  orders:undo reserve_stock 10ms"), tree.render());
    }
}
