package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import microservices.correlationid.CorrelationId;
import microservices.correlationid.CorrelationMiddleware;
import microservices.correlationid.Handler;
import microservices.correlationid.Request;
import microservices.correlationid.Response;
import microservices.distributedtracing.Propagation;
import microservices.distributedtracing.SequentialIdGenerator;
import microservices.distributedtracing.Span;
import microservices.distributedtracing.SpanCollector;
import microservices.distributedtracing.SpanContext;
import microservices.distributedtracing.SpanData;
import microservices.distributedtracing.SpanStatus;
import microservices.distributedtracing.TraceException;
import microservices.distributedtracing.TraceTree;
import microservices.distributedtracing.Tracer;
import microservices.logaggregation.Aggregator;
import microservices.logaggregation.LogLevel;
import microservices.logaggregation.LogLines;
import microservices.logaggregation.LogQuery;
import microservices.logaggregation.LogRecord;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

/**
 * distributedtracing.json, logaggregation.json and correlationid.json.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class ObservabilityFixturesTest {

    private static Stream<JsonNode> list(String fixture, String key) {
        return StreamSupport.stream(Fixtures.load(fixture).get(key).spliterator(), false);
    }

    private static String textOrNull(JsonNode n) {
        return n.isNull() ? null : n.asText();
    }

    private static Map<String, String> stringMap(JsonNode object) {
        Map<String, String> out = new LinkedHashMap<>();
        object.fields().forEachRemaining(e -> out.put(e.getKey(), e.getValue().asText()));
        return out;
    }

    // ----- distributedtracing -------------------------------------------------------------------

    @TestFactory
    Stream<DynamicTest> traceparent() {
        return list("distributedtracing", "traceparent").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Optional<SpanContext> ctx = Propagation.parseTraceparent(c.get("header").asText());
            assertEquals(textOrNull(c.get("expected")), ctx.map(Propagation::formatTraceparent).orElse(null));
        }));
    }

    /** One script: shared clock, ids and collector; one tracer per service. */
    private static final class World {
        final AtomicLong clock = new AtomicLong();
        final SequentialIdGenerator ids = new SequentialIdGenerator();
        final SpanCollector collector = new SpanCollector();
        final Map<String, Tracer> tracers = new HashMap<>();
        final Map<String, Span> spans = new HashMap<>();

        Tracer tracer(String service) {
            return tracers.computeIfAbsent(service, s -> new Tracer(s, clock::get, ids, collector));
        }

        Object started(String handle, Span span) {
            spans.put(handle, span);
            return Propagation.formatTraceparent(span.context());
        }

        Object run(JsonNode op) {
            String kind = op.get(0).asText();
            switch (kind) {
                case "advance" -> {
                    clock.addAndGet(op.get(1).asLong());
                    return null;
                }
                case "start" -> {
                    SpanContext parent = op.get(4).isNull() ? null : spans.get(op.get(4).asText()).context();
                    return started(op.get(1).asText(), tracer(op.get(2).asText()).startSpan(op.get(3).asText(), parent));
                }
                case "start_via_header" -> {
                    Map<String, String> headers = Propagation.inject(spans.get(op.get(4).asText()).context(),
                            new HashMap<>());
                    return started(op.get(1).asText(),
                            tracer(op.get(2).asText()).startSpanFromHeaders(op.get(3).asText(), headers));
                }
                case "start_from_header" -> {
                    Map<String, String> headers = op.get(4).isNull() ? Map.of()
                            : Map.of("traceparent", op.get(4).asText());
                    return started(op.get(1).asText(),
                            tracer(op.get(2).asText()).startSpanFromHeaders(op.get(3).asText(), headers));
                }
                case "collected" -> {
                    return collector.spans().stream().map(World::line).toList();
                }
                default -> {
                    return spanOp(kind, op);
                }
            }
        }

        Object spanOp(String kind, JsonNode op) {
            Span span = spans.get(op.get(1).asText());
            if (kind.equals("tree") || kind.equals("critical_path")) {
                TraceTree tree = TraceTree.buildTrace(collector.trace(span.traceId()));
                return kind.equals("tree") ? tree.render() : tree.criticalPath().stream()
                        .map(n -> n.span().service() + ":" + n.span().name()).toList();
            }
            try {
                switch (kind) {
                    case "attr" -> span.setAttribute(op.get(2).asText(), op.get(3).asText());
                    case "status" -> span.setStatus(op.get(2).asText());
                    case "end" -> span.end();
                    default -> throw new AssertionError("unknown op " + kind);
                }
            } catch (IllegalStateException | IllegalArgumentException e) {
                return Fixtures.ERROR;
            }
            return null;
        }

        static String line(SpanData s) {
            StringBuilder out = new StringBuilder(s.spanId() + " " + (s.parentId() == null ? "-" : s.parentId()) + " "
                    + s.service() + ":" + s.name() + " " + s.startMs() + ".." + s.endMs() + " " + s.status());
            s.attributes().forEach((k, v) -> out.append(' ').append(k).append('=').append(v));
            return out.toString();
        }
    }

    /** Converts a fixture value to plain Java objects (strings, lists, null) for comparison. */
    private static Object plain(JsonNode n) {
        if (n.isNull()) {
            return null;
        }
        if (n.isArray()) {
            List<Object> out = new ArrayList<>();
            n.forEach(x -> out.add(plain(x)));
            return out;
        }
        return n.asText();
    }

    @TestFactory
    Stream<DynamicTest> tracingScripts() {
        return list("distributedtracing", "scripts").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            World world = new World();
            List<Object> actual = new ArrayList<>();
            c.get("ops").forEach(op -> actual.add(world.run(op)));
            assertEquals(plain(c.get("expected")), actual);
        }));
    }

    @TestFactory
    Stream<DynamicTest> traceTrees() {
        return list("distributedtracing", "trees").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            List<SpanData> spans = new ArrayList<>();
            c.get("spans").forEach(s -> spans.add(new SpanData(s.get("trace_id").asText(), s.get("span_id").asText(),
                    textOrNull(s.get("parent_id")), s.get("name").asText(), s.get("service").asText(),
                    s.get("start_ms").asLong(), s.get("end_ms").asLong(), SpanStatus.valueOf(s.get("status").asText()))));
            JsonNode expected = c.get("expected");
            if (expected.isTextual()) {
                assertThrows(TraceException.class, () -> TraceTree.buildTrace(spans));
                return;
            }
            TraceTree tree = TraceTree.buildTrace(spans);
            assertEquals(plain(expected.get("tree")), tree.render());
            assertEquals(plain(expected.get("critical_path")), tree.criticalPath().stream()
                    .map(n -> n.span().service() + ":" + n.span().name()).toList());
        }));
    }

    // ----- logaggregation -----------------------------------------------------------------------

    @TestFactory
    Stream<DynamicTest> logParse() {
        return list("logaggregation", "parse").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Optional<LogRecord> r = LogLines.parseLine(c.get("service").asText(), c.get("line").asText());
            JsonNode e = c.get("expected");
            if (e.isNull()) {
                assertEquals(Optional.empty(), r);
                return;
            }
            assertEquals(new LogRecord(e.get("ts").asLong(), e.get("service").asText(),
                    LogLevel.valueOf(e.get("level").asText()), e.get("message").asText(), stringMap(e.get("fields"))),
                    r.orElseThrow());
        }));
    }

    @TestFactory
    Stream<DynamicTest> logFormat() {
        return list("logaggregation", "format").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            long ts = c.get("ts").asLong();
            LogLevel level = LogLevel.valueOf(c.get("level").asText());
            Map<String, String> fields = stringMap(c.get("fields"));
            assertEquals(c.get("json").asText(), LogLines.formatJsonLine(ts, level, c.get("message").asText(), fields));
            assertEquals(c.get("kv").asText(), LogLines.formatKeyValueLine(ts, level, c.get("message").asText(), fields));
        }));
    }

    private static LogQuery query(JsonNode q) {
        LogQuery query = LogQuery.all();
        if (q.has("service")) {
            query = query.withService(q.get("service").asText());
        }
        if (q.has("min_level")) {
            query = query.withMinLevel(q.get("min_level").asText());
        }
        query = query.withTimeRange(q.has("from_ts") ? q.get("from_ts").asLong() : null,
                q.has("to_ts") ? q.get("to_ts").asLong() : null);
        if (q.has("fields")) {
            for (Map.Entry<String, String> f : stringMap(q.get("fields")).entrySet()) {
                query = query.withField(f.getKey(), f.getValue());
            }
        }
        return query;
    }

    @TestFactory
    Stream<DynamicTest> logQueries() {
        return list("logaggregation", "cases").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Aggregator agg = new Aggregator();
            c.get("lines").forEach(l -> agg.ingest(l.get(0).asText(), l.get(1).asText()));
            assertEquals(c.get("expected_dropped").asLong(), agg.droppedCount());
            Map<String, Long> counts = new LinkedHashMap<>();
            agg.countByLevel().forEach((level, n) -> counts.put(level.name(), n));
            Map<String, Long> expectedCounts = new LinkedHashMap<>();
            c.get("expected_counts").fields().forEachRemaining(e -> expectedCounts.put(e.getKey(), e.getValue().asLong()));
            assertEquals(expectedCounts, counts);
            for (JsonNode q : c.get("queries")) {
                if (q.get("expected").isTextual()) {
                    assertThrows(IllegalArgumentException.class, () -> agg.query(query(q.get("query"))));
                    continue;
                }
                List<String> got = agg.query(query(q.get("query"))).stream()
                        .map(r -> r.timestampMs() + " " + r.service() + " " + r.level() + " " + r.message())
                        .collect(Collectors.toList());
                assertEquals(plain(q.get("expected")), got, q.get("query").toString());
            }
        }));
    }

    // ----- correlationid ------------------------------------------------------------------------

    @TestFactory
    Stream<DynamicTest> correlationValidation() {
        return list("correlationid", "validation").map(c -> DynamicTest.dynamicTest(c.get("name").asText(),
                () -> assertEquals(c.get("expected").asBoolean(),
                        CorrelationId.isValidCorrelationId(c.get("value").asText()))));
    }

    /** gateway (JSON logs) -> orders (key=value) -> payments (key=value), as the contract describes. */
    private static Handler checkoutChain(List<String> logs) {
        java.util.function.BiConsumer<String, String> sink = (service, line) -> logs.add(service + "|" + line);
        Handler pay = new CorrelationMiddleware("payments", CorrelationId.sequentialIds("pay-"), () -> 1000, sink)
                .wrap((req, ctx) -> {
                    ctx.log("INFO", "payment captured", Map.of("amount_cents", "1999"));
                    return Response.of(200, "paid");
                });
        Handler orders = new CorrelationMiddleware("orders", CorrelationId.sequentialIds("ord-"), () -> 1000, sink)
                .wrap((req, ctx) -> {
                    ctx.log("INFO", "creating order", Map.of("order_id", "42"));
                    ctx.call(pay, new Request("POST", "/payments"));
                    return Response.of(201, "order 42");
                });
        return new CorrelationMiddleware("gateway", CorrelationId.sequentialIds("gw-"), () -> 1000, sink,
                CorrelationMiddleware.LogFormat.JSON).wrap((req, ctx) -> {
                    ctx.log("INFO", "request received", Map.of("path", req.path()));
                    Response r = ctx.call(orders, new Request("POST", "/orders"));
                    ctx.log("INFO", "request completed", Map.of("status", String.valueOf(r.status())));
                    return Response.of(r.status(), r.body());
                });
    }

    @TestFactory
    Stream<DynamicTest> correlationRequests() {
        return list("correlationid", "requests").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            List<String> logs = new ArrayList<>();
            Response r = checkoutChain(logs).handle(new Request("GET", "/checkout", stringMap(c.get("headers")), ""));
            JsonNode e = c.get("expected");
            assertEquals(e.get("response_header").asText(), r.header(CorrelationId.CORRELATION_HEADER));
            assertEquals(e.get("status").asInt(), r.status());
            assertEquals(plain(e.get("logs")), logs);
        }));
    }
}
