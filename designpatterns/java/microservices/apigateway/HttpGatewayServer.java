package microservices.apigateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Exposes an {@link ApiGateway} over real HTTP using the JDK's built-in
 * {@code com.sun.net.httpserver} (no dependency). Binds to the loopback address on an ephemeral
 * port, which is what tests want: no port clashes, nothing reachable from the network.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpGatewayServer implements AutoCloseable {

    private final HttpServer server;

    /**
     * Starts the server.
     *
     * @param gateway the gateway to expose
     * @throws IOException if the socket cannot be opened
     */
    public HttpGatewayServer(ApiGateway gateway) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> serve(gateway, exchange));
        server.start();
    }

    /**
     * The port the server listens on.
     *
     * @return TCP port on 127.0.0.1
     */
    public int port() {
        return server.getAddress().getPort();
    }

    /** Stops the server immediately. */
    @Override
    public void close() {
        server.stop(0);
    }

    private static void serve(ApiGateway gateway, HttpExchange exchange) throws IOException {
        try (exchange) {
            Map<String, String> headers = new HashMap<>();
            for (Map.Entry<String, List<String>> e : exchange.getRequestHeaders().entrySet()) {
                // HttpServer capitalises names ("X-request-id"); normalise our one header of interest.
                String name = e.getKey().equalsIgnoreCase(ApiGateway.REQUEST_ID_HEADER)
                        ? ApiGateway.REQUEST_ID_HEADER : e.getKey();
                headers.put(name, String.join(",", e.getValue()));
            }
            String body;
            try (InputStream in = exchange.getRequestBody()) {
                body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            GatewayRequest request = new GatewayRequest(
                    exchange.getRequestMethod(), exchange.getRequestURI().getPath(), headers, body);

            GatewayResponse response = gateway.handle(request);

            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            response.headers().forEach((k, v) -> exchange.getResponseHeaders().set(k, v));
            exchange.sendResponseHeaders(response.status(), bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            }
        }
    }
}
