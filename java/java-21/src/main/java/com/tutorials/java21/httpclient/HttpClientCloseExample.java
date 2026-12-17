package com.tutorials.java21.httpclient;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/**
 * {@code HttpClient} is {@link AutoCloseable} since Java 21: {@code close()}, {@code shutdown()},
 * {@code shutdownNow()}, {@code awaitTermination(Duration)} and {@code isTerminated()}.
 *
 * <p>Before Java 21 an {@link HttpClient} had no way to release its selector thread and connection
 * pool; you could only drop the reference and wait for garbage collection. Now it can live in a
 * try-with-resources block. {@code close()} waits for in-flight requests to finish, then frees the
 * resources; {@code shutdownNow()} also aborts them.
 *
 * <p>This class also shows the other half of the Java 21 story: the tiny built-in
 * {@link HttpServer} running its handlers on virtual threads
 * ({@code server.setExecutor(Executors.newVirtualThreadPerTaskExecutor())}).
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpClientCloseExample {

    private HttpClientCloseExample() {
    }

    /**
     * Starts a local server on a free port (port 0) that answers {@code GET /hello?name=X} with
     * "Hello, X" and runs every exchange on its own virtual thread.
     *
     * @return the started server; the caller must {@code stop(0)} it
     * @throws IOException if the socket cannot be opened
     */
    public static HttpServer startHelloServer() throws IOException {
        // Port 0 = let the OS pick a free port; read it back with getAddress().getPort().
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/hello", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            String name = query != null && query.startsWith("name=") ? query.substring(5) : "world";
            byte[] body = ("Hello, " + name).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        // One virtual thread per exchange: blocking handler code scales without a pool.
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return server;
    }

    /**
     * Fetches a greeting with a client that is closed automatically.
     *
     * @param server a running hello server
     * @param name the name to greet
     * @return the response body
     * @throws IOException on I/O failure
     * @throws InterruptedException if interrupted while waiting
     */
    public static String fetchGreeting(HttpServer server, String name) throws IOException, InterruptedException {
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/hello?name=" + name);
        // New in 21: HttpClient implements AutoCloseable.
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri).build(),
                    HttpResponse.BodyHandlers.ofString());
            return response.body();
        } // close() runs here: waits for outstanding requests, then releases threads/connections
    }

    /**
     * Shows the lifecycle methods: after {@code shutdown()}, new requests are refused and the client
     * reaches the terminated state.
     *
     * @return "terminated=true"
     * @throws InterruptedException if interrupted while waiting
     */
    public static String lifecycle() throws InterruptedException {
        HttpClient client = HttpClient.newHttpClient();
        client.shutdown();                                        // stop accepting new requests
        boolean done = client.awaitTermination(java.time.Duration.ofSeconds(5));
        return "terminated=" + (done && client.isTerminated());
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== HttpClient is AutoCloseable (Java 21) ==");
        HttpServer server = null;
        try {
            server = startHelloServer();
            out.println("GET /hello?name=Duke -> " + fetchGreeting(server, "Duke"));
            out.println("after shutdown(): " + lifecycle());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } finally {
            if (server != null) {
                server.stop(0);
            }
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
