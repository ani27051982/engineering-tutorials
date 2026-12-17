package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import microservices.apigateway.ApiGateway;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.HttpGatewayServer;
import microservices.apigateway.Router;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The API gateway served over real HTTP on 127.0.0.1 with the JDK's built-in
 * server and client.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpGatewayTest {

    private HttpGatewayServer server;
    // NO_PROXY: a corporate proxy setting must never intercept calls to our own loopback server.
    private final HttpClient client = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @BeforeEach
    void start() throws Exception {
        Router router = new Router()
                .addRoute("/users", "user-service")
                .addRoute("/users/admin", "admin-service")
                .addRoute("/orders", "order-service");
        ApiGateway gateway = new ApiGateway(router)
                .register("user-service", req -> GatewayResponse.of(200, "users:" + req.path()))
                .register("admin-service", req -> GatewayResponse.of(200, "admin:" + req.method()))
                .register("order-service", req -> GatewayResponse.of(201, "created:" + req.body()));
        server = new HttpGatewayServer(gateway);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private HttpResponse<String> send(HttpRequest.Builder builder, String path) throws Exception {
        HttpRequest request = builder.uri(URI.create("http://127.0.0.1:" + server.port() + path))
                .timeout(Duration.ofSeconds(5))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void routesByLongestPrefixOverHttp() throws Exception {
        HttpResponse<String> users = send(HttpRequest.newBuilder().GET(), "/users/42");
        assertEquals(200, users.statusCode());
        assertEquals("users:/users/42", users.body());
        assertTrue(users.headers().firstValue(ApiGateway.REQUEST_ID_HEADER).isPresent());

        assertEquals("admin:GET", send(HttpRequest.newBuilder().GET(), "/users/admin/audit").body());
    }

    @Test
    void forwardsBodiesAndStatuses() throws Exception {
        HttpResponse<String> created = send(HttpRequest.newBuilder()
                .POST(HttpRequest.BodyPublishers.ofString("{\"sku\":\"A1\"}")), "/orders");
        assertEquals(201, created.statusCode());
        assertEquals("created:{\"sku\":\"A1\"}", created.body());
    }

    @Test
    void unknownPathIs404AndClientRequestIdIsKept() throws Exception {
        HttpResponse<String> missing = send(HttpRequest.newBuilder().GET()
                .header(ApiGateway.REQUEST_ID_HEADER, "trace-123"), "/usersx");
        assertEquals(404, missing.statusCode());
        assertEquals("trace-123", missing.headers().firstValue(ApiGateway.REQUEST_ID_HEADER).orElseThrow());
    }
}
