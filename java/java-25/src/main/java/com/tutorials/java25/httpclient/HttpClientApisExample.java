package com.tutorials.java25.httpclient;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;

/**
 * Two {@code java.net.http} additions in Java 25 (API changes, no JEP):
 * <ul>
 *   <li>{@link BodyHandlers#limiting(HttpResponse.BodyHandler, long)}: wraps a body handler and
 *       fails with an {@link IOException} if the body is larger than a limit. Protects a client
 *       from a server that sends gigabytes into {@code ofString()}.</li>
 *   <li>{@link HttpResponse#connectionLabel()}: an opaque label of the connection that carried
 *       the response, so you can tell whether two responses reused one connection (pooling).</li>
 * </ul>
 * The examples talk to a local {@link HttpServer} on an ephemeral port, so nothing leaves the
 * machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpClientApisExample {

    private HttpClientApisExample() {
    }

    /**
     * Starts a local server that answers {@code /size/<n>} with n bytes of 'x'.
     *
     * @return the started server (stop it when done)
     */
    public static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/size/", exchange -> {
                int size = Integer.parseInt(exchange.getRequestURI().getPath().substring("/size/".length()));
                byte[] body = "x".repeat(size).getBytes(StandardCharsets.US_ASCII);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Base URI of a started server.
     *
     * @param server the server
     * @return e.g. http://127.0.0.1:43123
     */
    public static URI baseUri(HttpServer server) {
        return URI.create("http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort());
    }

    /**
     * Downloads a body, refusing anything larger than {@code limit} bytes.
     *
     * @param client the client
     * @param uri what to fetch
     * @param limit maximum accepted body size in bytes
     * @return the body length, or "rejected: <exception>" when over the limit
     * @throws InterruptedException if interrupted
     */
    public static String fetchLimited(HttpClient client, URI uri, long limit) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri).build();
        try {
            HttpResponse<String> response = client.send(request, BodyHandlers.limiting(BodyHandlers.ofString(), limit));
            return "length " + response.body().length();
        } catch (IOException e) {
            return "rejected: " + e.getClass().getSimpleName();
        }
    }

    /**
     * Sends two requests in a row and compares their connection labels.
     *
     * @param client the client (HTTP/1.1, keep-alive)
     * @param uri what to fetch
     * @return true if both responses report the same, non-empty connection label
     * @throws IOException on I/O failure
     * @throws InterruptedException if interrupted
     */
    public static boolean sameConnection(HttpClient client, URI uri) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri).build();
        HttpResponse<String> first = client.send(request, BodyHandlers.ofString());
        HttpResponse<String> second = client.send(request, BodyHandlers.ofString());
        return first.connectionLabel().isPresent() && first.connectionLabel().equals(second.connectionLabel());
    }

    /**
     * Prints the walkthrough (no ports or labels are printed: they change every run).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== HttpClient: BodyHandlers.limiting and connectionLabel (Java 25) ==");
        HttpServer server = startServer();
        try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            URI base = baseUri(server);
            out.println("100-byte body, limit 1000 -> " + fetchLimited(client, base.resolve("/size/100"), 1000));
            out.println("5000-byte body, limit 1000 -> " + fetchLimited(client, base.resolve("/size/5000"), 1000));
            out.println("two requests share a connection label: " + sameConnection(client, base.resolve("/size/10")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } finally {
            server.stop(0);
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
