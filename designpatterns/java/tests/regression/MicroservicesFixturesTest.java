package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import microservices.apigateway.Router;
import microservices.circuitbreaker.CircuitBreaker;
import microservices.circuitbreaker.CircuitOpenException;
import microservices.retry.RetryConfig;
import microservices.retry.RetryExhaustedException;
import microservices.retry.RetryPolicy;
import microservices.saga.SagaOrchestrator;
import microservices.saga.SagaResult;
import microservices.saga.SagaStep;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

/**
 * apigateway.json, circuitbreaker.json, retry.json and saga.json.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MicroservicesFixturesTest {

    private static Stream<JsonNode> cases(String fixture) {
        return StreamSupport.stream(Fixtures.load(fixture).get("cases").spliterator(), false);
    }

    @TestFactory
    Stream<DynamicTest> apiGateway() {
        return cases("apigateway").flatMap(c -> {
            Router router = new Router();
            c.get("routes").forEach(r -> router.addRoute(r.get(0).asText(), r.get(1).asText()));
            return StreamSupport.stream(c.get("requests").spliterator(), false).map(req -> DynamicTest.dynamicTest(
                    c.get("name").asText() + " " + req.get("path").asText(),
                    () -> assertEquals(req.get("expected").asText(),
                            router.resolve(req.get("path").asText()).orElse("404"))));
        });
    }

    @TestFactory
    Stream<DynamicTest> circuitBreaker() {
        return cases("circuitbreaker").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            AtomicLong now = new AtomicLong();
            CircuitBreaker cb = new CircuitBreaker(c.get("failure_threshold").asInt(),
                    c.get("reset_timeout_ms").asLong(), now::get);
            List<String> actual = new ArrayList<>();
            for (JsonNode step : c.get("steps")) {
                now.set(step.get("t").asLong());
                boolean succeed = step.get("outcome").asText().equals("success");
                String result;
                try {
                    cb.call(() -> {
                        if (!succeed) {
                            throw new IllegalStateException("backend failure");
                        }
                        return "ok";
                    });
                    result = "ok";
                } catch (CircuitOpenException e) {
                    result = "rejected";
                } catch (IllegalStateException e) {
                    result = "error";
                }
                actual.add(result + "/" + cb.state().name());
            }
            List<String> expected = new ArrayList<>();
            c.get("expected").forEach(e -> expected.add(e.get("result").asText() + "/" + e.get("state").asText()));
            assertEquals(expected, actual);
        }));
    }

    @TestFactory
    Stream<DynamicTest> retry() {
        return cases("retry").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            JsonNode cfg = c.get("config");
            List<Long> delays = new ArrayList<>();
            RetryPolicy policy = new RetryPolicy(new RetryConfig(cfg.get("max_attempts").asInt(),
                    cfg.get("base_delay_ms").asLong(), cfg.get("multiplier").asLong(), cfg.get("max_delay_ms").asLong()),
                    delays::add);
            List<String> outcomes = Fixtures.strings(c.get("outcomes"));
            AtomicInteger attempts = new AtomicInteger();
            String result;
            try {
                result = policy.execute(() -> {
                    int i = attempts.getAndIncrement();
                    // Outcomes beyond the scripted list count as failures, as in the reference.
                    if (i < outcomes.size() && outcomes.get(i).equals("ok")) {
                        return "ok";
                    }
                    throw new IllegalStateException("attempt " + (i + 1) + " failed");
                });
            } catch (RetryExhaustedException e) {
                result = Fixtures.ERROR;
            }
            JsonNode expected = c.get("expected");
            assertEquals(expected.get("result").asText(), result);
            assertEquals(expected.get("attempts").asInt(), attempts.get());
            assertEquals(Fixtures.longs(expected.get("delays_ms")), delays);
        }));
    }

    @TestFactory
    Stream<DynamicTest> saga() {
        return cases("saga").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            List<SagaStep> steps = new ArrayList<>();
            for (JsonNode s : c.get("steps")) {
                String name = s.get("name").asText();
                boolean fail = s.get("fail").asBoolean();
                steps.add(SagaStep.of(name, () -> {
                    if (fail) {
                        throw new IllegalStateException(name + " failed");
                    }
                }, () -> {
                }));
            }
            SagaResult result = new SagaOrchestrator(steps).run();
            assertEquals(c.at("/expected/status").asText(), result.status().name());
            assertEquals(Fixtures.strings(c.at("/expected/log")), result.log());
        }));
    }
}
