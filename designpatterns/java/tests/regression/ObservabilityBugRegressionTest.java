package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import microservices.correlationid.CorrelationId;
import microservices.correlationid.CorrelationMiddleware;
import microservices.correlationid.Handler;
import microservices.correlationid.Request;
import microservices.correlationid.Response;
import microservices.distributedtracing.Propagation;
import microservices.distributedtracing.SequentialIdGenerator;
import microservices.distributedtracing.Span;
import microservices.distributedtracing.SpanCollector;
import microservices.distributedtracing.Tracer;
import microservices.logaggregation.Aggregator;
import microservices.logaggregation.LogQuery;
import microservices.logaggregation.LogRecord;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Bugs in the observability lessons that are easy to reintroduce. Each test
 * name says which.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class ObservabilityBugRegressionTest {

    private static Tracer tracer() {
        return new Tracer("s", () -> 0, new SequentialIdGenerator(), new SpanCollector());
    }

    @Test
    void traceparentWithAllZeroTraceIdMustStartANewTrace() {
        // Bug: accepting an all-zero trace id glued unrelated requests into one giant trace.
        String header = "00-" + "0".repeat(32) + "-00f067aa0ba902b7-01";
        assertEquals(Optional.empty(), Propagation.parseTraceparent(header));
        Span span = tracer().startSpanFromHeaders("x", Map.of("traceparent", header));
        assertNull(span.parentId());
        assertFalse(span.traceId().equals("0".repeat(32)));
    }

    @Test
    void childSpanMustKeepTheParentTraceId() {
        // Bug: drawing a fresh trace id for every span split one request into many traces.
        Tracer t = tracer();
        Span root = t.startSpan("root");
        Span grandchild = t.startSpan("b", t.startSpan("a", root.context()).context());
        assertEquals(root.traceId(), grandchild.traceId());
    }

    @Test
    void queryResultsWithEqualTimestampsKeepArrivalOrder() {
        // Bug: sorting by (timestamp, service) or with an unstable sort reordered same-millisecond lines.
        Aggregator agg = new Aggregator();
        agg.ingest("zeta", "ts=5 level=INFO msg=first");
        agg.ingest("alpha", "ts=5 level=INFO msg=second");
        agg.ingest("mid", "ts=5 level=INFO msg=third");
        assertEquals(List.of("first", "second", "third"),
                agg.query(LogQuery.all()).stream().map(LogRecord::message).toList());
    }

    @Test
    void unparseableLineIsCountedNotThrown() {
        // Bug: one malformed line threw out of ingest and stopped the whole pipeline.
        Aggregator agg = new Aggregator();
        assertFalse(agg.ingest("orders", "{\"ts\":1,\"level\":\"INFO\",\"msg\":\"x\""));
        assertTrue(agg.ingest("orders", "ts=2 level=INFO msg=y"));
        assertEquals(1, agg.droppedCount());
    }

    @Test
    void invalidIncomingCorrelationIdIsReplacedNotEchoed() {
        // Bug: echoing the raw header let a client inject CR/LF and forge headers and log lines.
        List<String> lines = new ArrayList<>();
        Handler h = new CorrelationMiddleware("gw", CorrelationId.sequentialIds("gw-"), () -> 0,
                (s, line) -> lines.add(line)).wrap((req, ctx) -> Response.of(200, ""));
        Response r = h.handle(new Request("GET", "/",
                Map.of(CorrelationId.CORRELATION_HEADER, "x\r\nSet-Cookie: admin=1"), ""));
        assertEquals("gw-1", r.header(CorrelationId.CORRELATION_HEADER));
        assertTrue(lines.stream().noneMatch(l -> l.contains("Set-Cookie")));
    }

    @Test
    void downstreamRequestCarriesTheSameIdNotANewOne() {
        // Bug: the downstream service generated its own id because the caller forgot the header.
        List<String> seen = new ArrayList<>();
        Handler pay = new CorrelationMiddleware("pay", CorrelationId.sequentialIds("pay-"), () -> 0, (s, l) -> { })
                .wrap((req, ctx) -> {
                    seen.add(ctx.correlationId());
                    return Response.of(200, "");
                });
        new CorrelationMiddleware("orders", CorrelationId.sequentialIds("ord-"), () -> 0, (s, l) -> { })
                .wrap((req, ctx) -> ctx.call(pay, new Request("POST", "/pay")))
                .handle(new Request("GET", "/", Map.of(CorrelationId.CORRELATION_HEADER, "abc"), ""));
        assertEquals(List.of("abc"), seen);
    }

    @Test
    void controlCharactersCannotForgeOrGarbleAKeyValueLine() {
        // Bug: only \\n was escaped, so a bare CR, a terminal escape or a line separator reached the log.
        List<String> lines = new ArrayList<>();
        new CorrelationMiddleware("gw", CorrelationId.sequentialIds("gw-"), () -> 0, (s, line) -> lines.add(line))
                .wrap((req, ctx) -> {
                    ctx.log("INFO", "ok\rts=1", Map.of("agent", "\33[2K\u2028\t", "path", "/a\r\n\"\\"));
                    return Response.of(200, "");
                })
                .handle(new Request("GET", "/"));
        assertEquals(List.of("ts=0 level=INFO msg=\"ok\\rts=1\" agent=\"\\u001b[2K\\u2028\t\" correlation_id=gw-1 "
                + "path=\"/a\\r\\n\\\"\\\\\""), lines);
    }
}
