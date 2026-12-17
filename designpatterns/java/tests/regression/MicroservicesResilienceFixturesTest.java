package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import microservices.bulkhead.BulkheadRegistry;
import microservices.fallback.FallbackChain;
import microservices.fallback.FallbackResult;
import microservices.fallback.NoFallbackLeftException;
import microservices.healthcheck.CheckResult;
import microservices.healthcheck.HealthChecker;
import microservices.healthcheck.HealthReport;
import microservices.ratelimiter.RateLimitDecision;
import microservices.ratelimiter.RateLimiter;
import microservices.timeout.CallTimeoutException;
import microservices.timeout.Deadline;
import microservices.timeout.DeadlineExceededException;
import microservices.timeout.ManualClock;
import microservices.timeout.SimulatedDownstream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

/**
 * bulkhead.json, ratelimiter.json, timeout.json, fallback.json and healthcheck.json. Each op's
 * result is turned into JSON and compared with the fixture's {@code expected} as a whole.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MicroservicesResilienceFixturesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Stream<JsonNode> cases(String fixture) {
        return StreamSupport.stream(Fixtures.load(fixture).get("cases").spliterator(), false);
    }

    /**
     * Converts a value to JSON by writing and re-reading it, so numbers get the same node types as
     * the parsed fixture (a {@code long} 1 and the fixture's {@code 1} must compare equal).
     */
    private static JsonNode json(Object value) {
        try {
            return MAPPER.readTree(MAPPER.writeValueAsString(value));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    @TestFactory
    Stream<DynamicTest> bulkhead() {
        return cases("bulkhead").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            BulkheadRegistry registry = new BulkheadRegistry();
            List<JsonNode> actual = new ArrayList<>();
            for (JsonNode op : c.get("ops")) {
                String name = op.get(1).asText();
                try {
                    actual.add(json(switch (op.get(0).asText()) {
                        case "register" -> {
                            registry.register(name, op.get(2).asInt(), op.get(3).asInt());
                            yield null;
                        }
                        case "acquire" -> registry.get(name).acquire(op.get(2).asText()).value();
                        case "release" -> registry.get(name).release(op.get(2).asText()).orElse(null);
                        case "active" -> registry.get(name).activeCount();
                        case "queued" -> registry.get(name).queuedCount();
                        case "rejected" -> registry.get(name).rejectedCount();
                        case "saturated" -> registry.get(name).isSaturated();
                        default -> throw new AssertionError(op);
                    }));
                } catch (IllegalArgumentException e) {
                    actual.add(json(Fixtures.ERROR));
                }
            }
            assertEquals(c.get("expected"), json(actual));
        }));
    }

    @TestFactory
    Stream<DynamicTest> rateLimiter() {
        return cases("ratelimiter").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            AtomicLong clock = new AtomicLong();
            RateLimiter limiter = new RateLimiter(c.get("args").get("capacity").asLong(),
                    c.get("args").get("refill_per_second").asLong(), clock::get);
            List<JsonNode> actual = new ArrayList<>();
            for (JsonNode op : c.get("ops")) {
                clock.set(op.get(1).asLong());
                try {
                    if (op.get(0).asText().equals("try_acquire")) {
                        RateLimitDecision d = limiter.tryAcquire(op.get(2).asText());
                        ObjectNode node = MAPPER.createObjectNode();
                        node.put("allowed", d.allowed());
                        node.put("retry_after_ms", d.retryAfterMillis());
                        node.put("remaining", d.remaining());
                        actual.add(node);
                    } else {
                        limiter.setOverride(op.get(2).asText(), op.get(3).asLong(), op.get(4).asLong());
                        actual.add(json(null));
                    }
                } catch (IllegalArgumentException e) {
                    actual.add(json(Fixtures.ERROR));
                }
            }
            assertEquals(c.get("expected"), json(actual));
        }));
    }

    @TestFactory
    Stream<DynamicTest> timeout() {
        return cases("timeout").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            ManualClock clock = new ManualClock(0);
            Deadline deadline = new Deadline(clock, c.get("budget_ms").asLong());
            List<JsonNode> actual = new ArrayList<>();
            for (JsonNode call : c.get("calls")) {
                SimulatedDownstream<String> downstream = new SimulatedDownstream<>(clock,
                        call.get("duration_ms").asLong(), call.get("service").asText());
                AtomicLong given = new AtomicLong();
                String result;
                try {
                    if (call.has("timeout_ms")) {
                        deadline.call(t -> {
                            given.set(t);
                            return downstream.call(t);
                        }, call.get("timeout_ms").asLong());
                    } else {
                        deadline.call(t -> {
                            given.set(t);
                            return downstream.call(t);
                        });
                    }
                    result = "ok";
                } catch (CallTimeoutException e) {
                    result = "timeout";
                } catch (DeadlineExceededException e) {
                    result = "skipped";
                }
                ObjectNode node = MAPPER.createObjectNode();
                node.put("result", result);
                node.put("timeout_ms", given.get());
                node.put("remaining_ms", deadline.remainingMillis());
                actual.add(node);
            }
            assertEquals(c.get("expected"), json(actual));
        }));
    }

    @TestFactory
    Stream<DynamicTest> fallback() {
        return cases("fallback").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            JsonNode[] current = new JsonNode[1];
            FallbackChain<String> chain = new FallbackChain<>(key -> {
                if (!current[0].get("primary").asText().equals("ok")) {
                    throw new IllegalStateException("engine down");
                }
                return current[0].get("value").asText();
            }, c.get("default").isNull() ? null : () -> c.get("default").asText());
            List<JsonNode> actual = new ArrayList<>();
            for (JsonNode request : c.get("requests")) {
                current[0] = request;
                try {
                    FallbackResult<String> r = chain.get(request.get("key").asText());
                    actual.add(json(Map.of("value", r.value(), "source", r.source().value())));
                } catch (NoFallbackLeftException e) {
                    actual.add(json(Fixtures.ERROR));
                }
            }
            assertEquals(c.get("expected"), json(actual));
        }));
    }

    /** A check answering what the fixture's "set" op said; "THROW" throws. Counts its runs. */
    private static final class ScriptedCheck implements java.util.function.Supplier<CheckResult> {
        String answer = "UP";
        int runs;

        @Override
        public CheckResult get() {
            runs++;
            return switch (answer) {
                case "UP" -> CheckResult.up("");
                case "THROW" -> throw new IllegalStateException("check crashed");
                default -> CheckResult.down("scripted");
            };
        }
    }

    @TestFactory
    Stream<DynamicTest> healthCheck() {
        return cases("healthcheck").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            AtomicLong clock = new AtomicLong();
            AtomicBoolean live = new AtomicBoolean(true);
            HealthChecker health = new HealthChecker(clock::get, c.get("ttl_ms").asLong(),
                    () -> live.get() ? CheckResult.up("") : CheckResult.down("broken"));
            Map<String, ScriptedCheck> checks = new HashMap<>();
            for (JsonNode component : c.get("components")) {
                ScriptedCheck check = new ScriptedCheck();
                checks.put(component.get(0).asText(), check);
                health.register(component.get(0).asText(), component.get(1).asBoolean(), check);
            }
            List<JsonNode> actual = new ArrayList<>();
            for (JsonNode op : c.get("ops")) {
                switch (op.get(0).asText()) {
                    case "set" -> {
                        checks.get(op.get(1).asText()).answer = op.get(2).asText();
                        actual.add(json(null));
                    }
                    case "set_live" -> {
                        live.set(op.get(1).asBoolean());
                        actual.add(json(null));
                    }
                    case "runs" -> actual.add(json(checks.get(op.get(1).asText()).runs));
                    case "readiness" -> {
                        clock.set(op.get(1).asLong());
                        actual.add(encode(health.readiness(), true));
                    }
                    case "liveness" -> {
                        clock.set(op.get(1).asLong());
                        actual.add(encode(health.liveness(), false));
                    }
                    default -> throw new AssertionError(op);
                }
            }
            assertEquals(c.get("expected"), json(actual));
        }));
    }

    private static JsonNode encode(HealthReport report, boolean withComponents) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("status", report.status().name());
        node.put("http_status", report.httpStatus());
        if (withComponents) {
            ObjectNode components = node.putObject("components");
            report.components().forEach((name, health) -> components.put(name, health.status().name()));
        }
        return node;
    }
}
