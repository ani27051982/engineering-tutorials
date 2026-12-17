package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import microservices.apicomposition.CompositionException;
import microservices.apicomposition.Order;
import microservices.apicomposition.OrderDetails;
import microservices.apicomposition.OrderDetailsComposer;
import microservices.apicomposition.OrderLine;
import microservices.apicomposition.User;
import microservices.backendforfrontend.CatalogService;
import microservices.backendforfrontend.MobileBff;
import microservices.backendforfrontend.Product;
import microservices.backendforfrontend.WebBff;
import microservices.pubsub.PubSubBroker;
import microservices.servicediscovery.DiscoveryClient;
import microservices.servicediscovery.ServiceInstance;
import microservices.servicediscovery.ServiceRegistry;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

/**
 * servicediscovery.json, apicomposition.json, backendforfrontend.json and
 * pubsub.json.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MicroservicesCommunicationFixturesTest {

    // Results are written to JSON with snake_case names and read back, so numbers compare as the
    // fixture's (IntNode vs LongNode would otherwise differ) and field names match the contract.
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);

    private static JsonNode json(Object value) {
        try {
            return MAPPER.readTree(MAPPER.writeValueAsString(value));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Stream<JsonNode> cases(String fixture) {
        return StreamSupport.stream(Fixtures.load(fixture).get("cases").spliterator(), false);
    }

    /** Runs one op, mapping any RuntimeException to the fixture's "error". */
    private static JsonNode attempt(java.util.function.Supplier<Object> op) {
        try {
            return json(op.get());
        } catch (RuntimeException e) {
            return json(Fixtures.ERROR);
        }
    }

    @TestFactory
    Stream<DynamicTest> serviceDiscovery() {
        return cases("servicediscovery").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            AtomicLong now = new AtomicLong();
            ServiceRegistry registry = new ServiceRegistry(c.get("ttl_ms").asLong(), now::get);
            DiscoveryClient client = new DiscoveryClient(registry);
            List<JsonNode> actual = new ArrayList<>();
            for (JsonNode op : c.get("ops")) {
                Function<Integer, String> arg = i -> op.get(i).asText();
                actual.add(attempt(() -> switch (op.get(0).asText()) {
                    case "advance" -> {
                        now.addAndGet(op.get(1).asLong());
                        yield null;
                    }
                    case "register" -> {
                        registry.register(arg.apply(1), arg.apply(2), arg.apply(3));
                        yield null;
                    }
                    case "heartbeat" -> {
                        registry.heartbeat(arg.apply(1), arg.apply(2));
                        yield null;
                    }
                    case "deregister" -> registry.deregister(arg.apply(1), arg.apply(2));
                    case "evict_expired" -> registry.evictExpired();
                    case "healthy_instances" -> registry.healthyInstances(arg.apply(1)).stream()
                            .map(ServiceInstance::instanceId).toList();
                    case "next_instance" -> client.nextInstance(arg.apply(1)).address();
                    default -> throw new AssertionError("unknown op " + op);
                }));
            }
            assertEquals(json(c.get("expected")), json(actual));
        }));
    }

    @TestFactory
    Stream<DynamicTest> pubSub() {
        return cases("pubsub").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            AtomicLong now = new AtomicLong();
            PubSubBroker broker = new PubSubBroker(c.get("visibility_timeout_ms").asLong(), now::get);
            List<JsonNode> actual = new ArrayList<>();
            for (JsonNode op : c.get("ops")) {
                Function<Integer, String> arg = i -> op.get(i).asText();
                actual.add(attempt(() -> switch (op.get(0).asText()) {
                    case "advance" -> {
                        now.addAndGet(op.get(1).asLong());
                        yield null;
                    }
                    case "subscribe" -> {
                        broker.subscribe(arg.apply(1), arg.apply(2));
                        yield null;
                    }
                    case "unsubscribe" -> broker.unsubscribe(arg.apply(1));
                    case "publish" -> broker.publish(arg.apply(1), arg.apply(2));
                    case "poll" -> broker.poll(arg.apply(1), op.get(2).asInt());
                    case "ack" -> broker.ack(arg.apply(1), arg.apply(2));
                    case "pending_count" -> broker.pendingCount(arg.apply(1));
                    default -> throw new AssertionError("unknown op " + op);
                }));
            }
            assertEquals(json(c.get("expected")), json(actual));
        }));
    }

    @TestFactory
    Stream<DynamicTest> apiComposition() {
        JsonNode fixture = Fixtures.load("apicomposition");
        JsonNode data = fixture.get("downstream");
        return StreamSupport.stream(fixture.get("cases").spliterator(), false)
                .map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
                    Set<String> failing = Set.copyOf(Fixtures.strings(c.get("failing")));
                    // A missing record throws too (get() returns null -> NullPointerException is a
                    // RuntimeException, like any downstream failure).
                    OrderDetailsComposer composer = new OrderDetailsComposer(
                            id -> {
                                check(failing, "users");
                                return new User(id, data.get("users").get(id).get("name").asText());
                            },
                            id -> {
                                check(failing, "orders");
                                JsonNode raw = data.get("orders").get(id);
                                List<OrderLine> lines = new ArrayList<>();
                                raw.get("items").forEach(l -> lines.add(
                                        new OrderLine(l.get(0).asText(), l.get(1).asInt(), l.get(2).asLong())));
                                return new Order(id, raw.get("user_id").asText(), lines);
                            },
                            id -> {
                                check(failing, "recommendations");
                                return Fixtures.strings(data.get("recommendations").get(id));
                            });
                    JsonNode actual;
                    try {
                        OrderDetails d = composer.getOrderDetails(c.get("user_id").asText(), c.get("order_id").asText());
                        java.util.LinkedHashMap<String, Object> view = new java.util.LinkedHashMap<>();
                        view.put("order_id", d.orderId());
                        view.put("user_name", d.userName());
                        view.put("total_cents", d.totalCents());
                        view.put("item_count", d.itemCount());
                        view.put("recommendations", d.recommendations());
                        view.put("errors", d.errors());
                        actual = json(view);
                    } catch (CompositionException e) {
                        actual = json(Fixtures.ERROR);
                    }
                    assertEquals(c.get("expected"), actual);
                }));
    }

    private static void check(Set<String> failing, String service) {
        if (failing.contains(service)) {
            throw new IllegalStateException(service + " timed out");
        }
    }

    @TestFactory
    Stream<DynamicTest> backendForFrontend() {
        JsonNode fixture = Fixtures.load("backendforfrontend");
        List<Product> products = new ArrayList<>();
        for (JsonNode p : fixture.get("products")) {
            products.add(new Product(p.get("id").asText(), p.get("name").asText(), p.get("description").asText(),
                    p.get("price_cents").asLong(), p.get("image_url").asText(), p.get("category").asText(),
                    p.get("stock").asInt(), p.get("weight_grams").asInt()));
        }
        CatalogService catalog = new CatalogService(products);
        MobileBff mobile = new MobileBff(catalog, fixture.get("mobile_page_size").asInt());
        WebBff web = new WebBff(catalog, fixture.get("web_page_size").asInt(), fixture.get("related_limit").asInt());
        Map<String, Function<JsonNode, Object>> endpoints = Map.of(
                "mobile/product_list", a -> mobile.productList(a.asInt()),
                "mobile/product_detail", a -> mobile.productDetail(a.asText()),
                "web/product_list", a -> web.productList(a.asInt()),
                "web/product_detail", a -> web.productDetail(a.asText()));
        return StreamSupport.stream(fixture.get("cases").spliterator(), false).flatMap(c ->
                StreamSupport.stream(c.get("requests").spliterator(), false).map(r -> DynamicTest.dynamicTest(
                        c.get("name").asText() + " " + r.get("client").asText() + " " + r.get("op").asText()
                                + " " + r.get("arg").asText(),
                        () -> {
                            Function<JsonNode, Object> endpoint =
                                    endpoints.get(r.get("client").asText() + "/" + r.get("op").asText());
                            assertEquals(r.get("expected"), attempt(() -> endpoint.apply(r.get("arg"))));
                        })));
    }
}
