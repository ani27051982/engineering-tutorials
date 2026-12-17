package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import microservices.apicomposition.CompositionException;
import microservices.apicomposition.Order;
import microservices.apicomposition.OrderDetails;
import microservices.apicomposition.OrderDetailsComposer;
import microservices.apicomposition.OrderLine;
import microservices.apicomposition.User;
import microservices.apigateway.ApiGateway;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.HttpGatewayServer;
import microservices.apigateway.Router;
import microservices.backendforfrontend.CatalogService;
import microservices.backendforfrontend.MobileBff;
import microservices.backendforfrontend.MobileProductCard;
import microservices.backendforfrontend.Product;
import microservices.pubsub.Message;
import microservices.pubsub.PubSubBroker;
import microservices.servicediscovery.DiscoveryClient;
import microservices.servicediscovery.ServiceRegistry;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Gateway -&gt; mobile BFF -&gt; service discovery + API composition -&gt; pub/sub.
 *
 * <p>The mobile BFF answers {@code GET /mobile/orders/{id}} for the user in {@code X-User-Id}. It
 * finds an instance of each downstream service through the {@link DiscoveryClient} (round robin),
 * composes the response with the {@link OrderDetailsComposer} and publishes {@code order.viewed},
 * which an analytics subscription on {@code order.*} polls and acknowledges. The last test sends
 * one composed request over real HTTP on 127.0.0.1.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class BffDiscoveryCompositionTest {

    private final AtomicLong clock = new AtomicLong();
    private final ServiceRegistry registry = new ServiceRegistry(10_000, clock::get);
    private final DiscoveryClient discovery = new DiscoveryClient(registry);
    private final PubSubBroker broker = new PubSubBroker(5_000, clock::get);
    /** Stands in for the network: address -&gt; calls received. */
    private final Map<String, Integer> calls = new HashMap<>();
    private final ApiGateway gateway;

    BffDiscoveryCompositionTest() {
        registry.register("users", "users-a", "10.0.1.1:80");
        registry.register("users", "users-b", "10.0.1.2:80");
        registry.register("orders", "orders-a", "10.0.2.1:80");
        registry.register("recommendations", "recs-a", "10.0.3.1:80");
        broker.subscribe("analytics", "order.*");

        // Each downstream proxy looks up a fresh instance per call, then "sends" the request to it.
        OrderDetailsComposer composer = new OrderDetailsComposer(
                userId -> {
                    hit("users");
                    return new User(userId, Map.of("u-1", "Ada").get(userId));
                },
                orderId -> {
                    hit("orders");
                    if (!orderId.equals("o-1")) {
                        throw new IllegalArgumentException("no order " + orderId);
                    }
                    return new Order("o-1", "u-1", List.of(new OrderLine("book", 2, 1500), new OrderLine("pen", 1, 250)));
                },
                userId -> {
                    hit("recommendations");
                    return List.of("lamp", "desk");
                });
        MobileBff mobile = new MobileBff(new CatalogService(List.of(
                new Product("p1", "Trail Shoe", "Light", 8999, "https://img/p1.jpg", "shoes", 3, 640))));

        gateway = new ApiGateway(new Router().addRoute("/mobile", "mobile-bff"))
                .register("mobile-bff", request -> mobileBff(request, composer, mobile));
    }

    private void hit(String service) {
        calls.merge(discovery.nextInstance(service).address(), 1, Integer::sum);
    }

    private GatewayResponse mobileBff(GatewayRequest request, OrderDetailsComposer composer, MobileBff mobile) {
        String[] parts = request.path().substring(1).split("/"); // mobile, orders, <id>
        if (parts.length == 2 && parts[1].equals("products")) {
            StringBuilder body = new StringBuilder();
            for (MobileProductCard card : mobile.productList(1).items()) {
                body.append(card.id()).append(':').append(card.thumbnailUrl());
            }
            return GatewayResponse.of(200, body.toString());
        }
        String userId = header(request, "X-User-Id");
        OrderDetails d;
        try {
            d = composer.getOrderDetails(userId, parts[2]);
        } catch (CompositionException e) {
            return GatewayResponse.of(502, "cannot build order details: " + e.part());
        }
        broker.publish("order.viewed", d.orderId() + ":" + userId);
        String recs = d.recommendations() == null ? "-" : String.join(",", d.recommendations());
        return GatewayResponse.of(200, "order=" + d.orderId() + " user=" + d.userName() + " total_cents="
                + d.totalCents() + " items=" + d.itemCount() + " recommendations=" + recs
                + " errors=" + String.join(",", d.errors()));
    }

    /** Header lookup ignoring case: the JDK server delivers "X-user-id". */
    private static String header(GatewayRequest request, String name) {
        for (Map.Entry<String, String> e : request.headers().entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return "";
    }

    private GatewayResponse get(String path) {
        return gateway.handle(new GatewayRequest("GET", path, Map.of("X-User-Id", "u-1"), ""));
    }

    private static final String FULL_BODY =
            "order=o-1 user=Ada total_cents=3250 items=3 recommendations=lamp,desk errors=";

    @Test
    void composedOrderDetailsThroughTheGateway() {
        GatewayResponse response = get("/mobile/orders/o-1");
        assertEquals(200, response.status());
        assertEquals(FULL_BODY, response.body());
        assertEquals("req-1", response.headers().get(ApiGateway.REQUEST_ID_HEADER));
    }

    @Test
    void discoverySpreadsUserCallsOverBothInstances() {
        get("/mobile/orders/o-1");
        get("/mobile/orders/o-1");
        assertEquals(1, calls.get("10.0.1.1:80"));
        assertEquals(1, calls.get("10.0.1.2:80"));
        assertEquals(2, calls.get("10.0.2.1:80"));
    }

    @Test
    void orderViewedEventReachesAnalyticsOnceAcknowledged() {
        get("/mobile/orders/o-1");
        List<Message> messages = broker.poll("analytics", 10);
        assertEquals(1, messages.size());
        assertEquals("order.viewed", messages.get(0).topic());
        assertEquals("o-1:u-1", messages.get(0).payload());
        assertTrue(broker.ack("analytics", messages.get(0).id()));
        assertEquals(0, broker.pendingCount("analytics"));
    }

    @Test
    void expiredRecommendationsInstanceGivesAPartialResponse() {
        clock.set(6_000);
        registry.heartbeat("users", "users-a");
        registry.heartbeat("users", "users-b");
        registry.heartbeat("orders", "orders-a");
        clock.set(10_000); // recs-a missed its heartbeat and expired
        GatewayResponse response = get("/mobile/orders/o-1");
        assertEquals(200, response.status());
        assertTrue(response.body().endsWith("recommendations=- errors=recommendations"), response.body());
    }

    @Test
    void missingOrderIsABadGatewayAndPublishesNothing() {
        GatewayResponse response = get("/mobile/orders/o-404");
        assertEquals(502, response.status());
        assertEquals("cannot build order details: order", response.body());
        assertEquals(0, broker.pendingCount("analytics"));
    }

    @Test
    void mobileProductListIsServedByTheSameBff() {
        assertEquals("p1:https://img/p1.jpg?w=200", get("/mobile/products").body());
    }

    @Test
    void oneComposedRequestOverRealHttp() throws Exception {
        // NO_PROXY: a proxy setting must never intercept calls to our own loopback server.
        HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        try (HttpGatewayServer server = new HttpGatewayServer(gateway)) {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + server.port() + "/mobile/orders/o-1"))
                    .header("X-User-Id", "u-1")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals(FULL_BODY, response.body());
            assertEquals("req-1", response.headers().firstValue(ApiGateway.REQUEST_ID_HEADER).orElseThrow());
        }
        assertEquals("o-1:u-1", broker.poll("analytics", 10).get(0).payload());
    }
}
