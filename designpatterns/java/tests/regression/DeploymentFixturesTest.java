package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import microservices.apigateway.ApiGateway;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.ServiceHandler;
import microservices.bluegreen.BlueGreenDeployment;
import microservices.bluegreen.DeploymentException;
import microservices.canary.CanaryException;
import microservices.canary.CanaryRelease;
import microservices.canary.StableHash;
import microservices.canary.VersionMetrics;
import microservices.featureflags.AttributeRule;
import microservices.featureflags.Evaluation;
import microservices.featureflags.EvaluationContext;
import microservices.featureflags.FeatureFlags;
import microservices.featureflags.FlagDefinition;
import microservices.featureflags.FlagException;
import microservices.featureflags.Reason;
import microservices.sidecar.RouteMetrics;
import microservices.sidecar.Sidecar;
import microservices.sidecar.SidecarConfig;
import microservices.stranglerfig.StranglerException;
import microservices.stranglerfig.StranglerRouter;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

/**
 * sidecar.json, stranglerfig.json, bluegreen.json, canary.json and
 * featureflags.json.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DeploymentFixturesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Stream<JsonNode> each(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    /** Runs an ops script: each op's result as JSON, "error" when the op threw one of the given types. */
    private static JsonNode runOps(JsonNode ops, Function<JsonNode, Object> dispatch, Class<?> errorType) {
        ArrayNode out = MAPPER.createArrayNode();
        for (JsonNode op : ops) {
            try {
                Object result = dispatch.apply(op);
                out.add(result == null ? NullNode.getInstance() : MAPPER.valueToTree(result));
            } catch (RuntimeException e) {
                if (!errorType.isInstance(e)) {
                    throw e;
                }
                out.add(Fixtures.ERROR);
            }
        }
        return out;
    }

    private static Set<String> set(JsonNode array) {
        return new HashSet<>(Fixtures.strings(array));
    }

    @TestFactory
    Stream<DynamicTest> sidecar() {
        return each(Fixtures.load("sidecar").get("cases")).map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            List<Integer> statuses = new ArrayList<>();
            List<String[]> calls = new ArrayList<>(); // {authorization, request id}
            ServiceHandler app = request -> {
                int index = calls.size();
                calls.add(new String[] {request.headers().getOrDefault(Sidecar.AUTHORIZATION_HEADER, ""),
                    request.headers().get(ApiGateway.REQUEST_ID_HEADER)});
                int status = statuses.isEmpty() ? 200 : statuses.get(Math.min(index, statuses.size() - 1));
                return GatewayResponse.of(status, request.method() + " " + request.path());
            };
            JsonNode cfg = c.get("config");
            Sidecar sidecar = new Sidecar(app, new SidecarConfig(cfg.get("auth_token").asText(),
                    cfg.get("retry_idempotent").asBoolean()));
            ArrayNode results = MAPPER.createArrayNode();
            for (JsonNode step : c.get("steps")) {
                if (step.get("op").asText().equals("reconfigure")) {
                    sidecar.reconfigure(new SidecarConfig(step.get("auth_token").asText(),
                            step.get("retry_idempotent").asBoolean()));
                    results.addNull();
                    continue;
                }
                statuses.clear();
                step.get("app_statuses").forEach(s -> statuses.add(s.asInt()));
                calls.clear();
                String clientId = step.get("request_id").asText();
                Map<String, String> headers = clientId.isEmpty() ? Map.of() : Map.of(ApiGateway.REQUEST_ID_HEADER, clientId);
                GatewayResponse response = sidecar.handle(
                        new GatewayRequest(step.get("method").asText(), step.get("path").asText(), headers, ""));
                String[] last = calls.get(calls.size() - 1);
                assertEquals(last[1], response.headers().get(ApiGateway.REQUEST_ID_HEADER));
                ObjectNode r = results.addObject();
                r.put("status", response.status());
                r.put("attempts", calls.size());
                r.put("request_id", last[1]);
                r.put("auth_seen", last[0]);
            }
            ObjectNode actual = MAPPER.createObjectNode();
            actual.set("results", results);
            actual.set("log", MAPPER.valueToTree(sidecar.log()));
            ArrayNode metrics = actual.putArray("metrics");
            for (RouteMetrics m : sidecar.metrics()) {
                metrics.addObject().put("route", m.route()).put("count", m.count()).put("errors", m.errors());
            }
            assertEquals(c.get("expected"), actual);
        }));
    }

    @TestFactory
    Stream<DynamicTest> stranglerFig() {
        return each(Fixtures.load("stranglerfig").get("cases")).map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Set<String> differs = set(c.get("modern_differs"));
            Set<String> fails = set(c.get("modern_fails"));
            int[] modernCalls = {0};
            ServiceHandler legacy = r -> GatewayResponse.of(200, "ok:" + r.path());
            ServiceHandler modern = r -> {
                modernCalls[0]++;
                if (fails.contains(r.path())) {
                    return GatewayResponse.of(500, "boom");
                }
                return GatewayResponse.of(200, "ok:" + r.path() + (differs.contains(r.path()) ? ":v2" : ""));
            };
            StranglerRouter router = new StranglerRouter(legacy, modern);
            JsonNode actual = runOps(c.get("ops"), op -> {
                String name = op.get(0).asText();
                switch (name) {
                    case "shadow" -> router.shadow(op.get(1).asText());
                    case "migrate" -> router.migrate(op.get(1).asText());
                    case "rollback" -> router.rollback(op.get(1).asText());
                    case "route" -> {
                        return router.route(op.get(1).asText());
                    }
                    case "handle" -> {
                        GatewayResponse r = router.handle(
                                new GatewayRequest(op.get(1).asText(), op.get(2).asText(), Map.of(), ""));
                        return r.status() + ":" + r.body();
                    }
                    case "mismatches" -> {
                        return router.mismatches();
                    }
                    case "routes" -> {
                        return router.routes();
                    }
                    case "modern_calls" -> {
                        return modernCalls[0];
                    }
                    default -> throw new AssertionError(name);
                }
                return null;
            }, StranglerException.class);
            assertEquals(c.get("expected"), actual);
        }));
    }

    @TestFactory
    Stream<DynamicTest> blueGreen() {
        return each(Fixtures.load("bluegreen").get("cases")).map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Set<String> unhealthy = set(c.get("unhealthy"));
            Function<String, ServiceHandler> handlerFor = version -> r -> r.path().equals("/health")
                    ? GatewayResponse.of(unhealthy.contains(version) ? 503 : 200, "health")
                    : GatewayResponse.of(200, version);
            String initial = c.get("initial_version").asText();
            BlueGreenDeployment bg = new BlueGreenDeployment(initial, handlerFor.apply(initial));
            JsonNode actual = runOps(c.get("ops"), op -> {
                String name = op.get(0).asText();
                return switch (name) {
                    case "deploy" -> bg.deploy(op.get(1).asText(), handlerFor.apply(op.get(1).asText()));
                    case "begin_switch" -> bg.beginSwitch();
                    case "complete_switch" -> bg.completeSwitch();
                    case "switch_over" -> bg.switchOver();
                    case "rollback" -> bg.rollback();
                    case "abort_switch" -> {
                        bg.abortSwitch();
                        yield null;
                    }
                    case "live" -> bg.live();
                    case "version" -> bg.versionOf(op.get(1).asText());
                    case "is_switching" -> bg.isSwitching();
                    case "serve" -> bg.handle(GatewayRequest.get(op.get(1).asText())).body();
                    default -> throw new AssertionError(name);
                };
            }, DeploymentException.class);
            assertEquals(c.get("expected"), actual);
        }));
    }

    @TestFactory
    Stream<DynamicTest> canary() {
        JsonNode fixture = Fixtures.load("canary");
        Stream<DynamicTest> stages = Stream.of(DynamicTest.dynamicTest("stages",
                () -> assertEquals(fixture.get("stages"), MAPPER.valueToTree(CanaryRelease.STAGES))));
        Stream<DynamicTest> hashes = each(fixture.get("hashes")).map(h -> DynamicTest.dynamicTest(
                "hash " + h.get("key").asText(), () -> {
                    assertEquals(h.get("fnv1a32").asLong(), StableHash.fnv1a32(h.get("key").asText()));
                    assertEquals(h.get("bucket").asInt(), StableHash.stableBucket(h.get("key").asText()));
                }));
        Stream<DynamicTest> cases = each(fixture.get("cases")).map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            JsonNode cfg = c.get("config");
            int canaryStatus = c.get("canary_status").asInt();
            CanaryRelease release = new CanaryRelease(r -> GatewayResponse.of(200, "stable"),
                    r -> GatewayResponse.of(canaryStatus, "canary"), cfg.get("threshold_per_mille").asInt(),
                    cfg.get("min_requests").asInt());
            Function<VersionMetrics, Object> pair = m -> List.of(m.requests(), m.errors());
            JsonNode actual = runOps(c.get("ops"), op -> {
                String name = op.get(0).asText();
                return switch (name) {
                    case "promote" -> release.promote();
                    case "rollback" -> {
                        release.rollback();
                        yield null;
                    }
                    case "percent" -> release.percent();
                    case "state" -> release.state().name();
                    case "route" -> release.route(op.get(1).asText());
                    case "bucket" -> StableHash.stableBucket(op.get(1).asText());
                    case "record" -> {
                        release.record(op.get(1).asText(), op.get(2).asBoolean());
                        yield null;
                    }
                    case "serve" -> {
                        GatewayResponse r = release.serve(op.get(1).asText(), GatewayRequest.get("/"));
                        yield r.body() + ":" + r.status();
                    }
                    case "metrics" -> pair.apply(release.metrics(op.get(1).asText()));
                    case "stage_metrics" -> pair.apply(release.stageMetrics());
                    default -> throw new AssertionError(name);
                };
            }, CanaryException.class);
            assertEquals(c.get("expected"), actual);
        }));
        return Stream.of(stages, hashes, cases).flatMap(s -> s);
    }

    private static FlagDefinition definition(JsonNode raw) {
        List<AttributeRule> rules = new ArrayList<>();
        raw.get("rules").forEach(r -> rules.add(new AttributeRule(r.get("attribute").asText(),
                r.get("equals").asText(), r.get("value").asBoolean())));
        return new FlagDefinition(raw.get("name").asText(), raw.get("enabled").asBoolean(),
                raw.get("default_value").asBoolean(), set(raw.get("allowlist")), set(raw.get("denylist")), rules,
                raw.get("rollout_percent").asInt());
    }

    @TestFactory
    Stream<DynamicTest> featureFlags() {
        JsonNode fixture = Fixtures.load("featureflags");
        Stream<DynamicTest> reasons = Stream.of(DynamicTest.dynamicTest("reasons", () -> {
            List<String> labels = new ArrayList<>();
            for (Reason r : Reason.values()) {
                labels.add(r.label());
            }
            assertEquals(Fixtures.strings(fixture.get("reasons")), labels);
        }));
        Stream<DynamicTest> buckets = each(fixture.get("buckets")).map(b -> DynamicTest.dynamicTest(
                "bucket " + b.get("key").asText(), () -> {
                    String key = b.get("flag").asText() + ":" + b.get("user").asText();
                    assertEquals(b.get("key").asText(), key);
                    assertEquals(b.get("fnv1a32").asLong(), StableHash.fnv1a32(key));
                    assertEquals(b.get("bucket").asInt(), StableHash.stableBucket(key));
                }));
        Stream<DynamicTest> cases = each(fixture.get("cases")).map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            FeatureFlags flags = new FeatureFlags();
            c.get("flags").forEach(f -> flags.define(definition(f)));
            JsonNode actual = runOps(c.get("ops"), op -> {
                String name = op.get(0).asText();
                switch (name) {
                    case "evaluate" -> {
                        Map<String, String> attributes = new HashMap<>();
                        op.get(3).fields().forEachRemaining(e -> attributes.put(e.getKey(), e.getValue().asText()));
                        Evaluation e = flags.evaluate(op.get(1).asText(),
                                new EvaluationContext(op.get(2).asText(), attributes), op.get(4).asBoolean());
                        return Map.of("value", e.value(), "reason", e.reason().label());
                    }
                    case "kill" -> flags.kill(op.get(1).asText());
                    case "enable" -> flags.enable(op.get(1).asText());
                    case "set_rollout" -> flags.setRollout(op.get(1).asText(), op.get(2).asInt());
                    case "define" -> flags.define(definition(op.get(1)));
                    default -> throw new AssertionError(name);
                }
                return null;
            }, FlagException.class);
            assertEquals(c.get("expected"), actual);
        }));
        return Stream.of(reasons, buckets, cases).flatMap(s -> s);
    }
}
