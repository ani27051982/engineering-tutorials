package com.tutorials.java11.httpclient;

import com.sun.net.httpserver.HttpExchange;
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
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * The standard HTTP client, {@code java.net.http.HttpClient} (JEP 321, standard in Java 11).
 *
 * <p>Before Java 11 the JDK only had {@code HttpURLConnection}: blocking, awkward to configure,
 * HTTP/1.1 only. Java 9 and 10 shipped a new client as an incubator module; Java 11 made it a
 * standard API in the {@code java.net.http} package. It has three main types:
 * <ul>
 *   <li>{@link HttpClient}: immutable, thread-safe, reusable; holds the connection pool,
 *       redirect policy, proxy, timeouts and the preferred HTTP version (HTTP/2 by default).</li>
 *   <li>{@link HttpRequest}: immutable request built with a builder (URI, method, headers, body
 *       publisher, per-request timeout).</li>
 *   <li>{@link HttpResponse}: status, headers and a body produced by a {@code BodyHandler}
 *       ({@code ofString()}, {@code ofLines()}, {@code ofFile(path)}, {@code discarding()}...).</li>
 * </ul>
 * Calls are either synchronous ({@code send}, blocks) or asynchronous ({@code sendAsync}, returns
 * a {@link CompletableFuture}).
 *
 * <p>So that the tutorial never touches the internet, every call goes to a tiny local server
 * built with the JDK's own {@code com.sun.net.httpserver} on port 0 (the OS picks a free port).
 *
 * <p>Status: Standard (JEP 321).
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpClientExample {

    private HttpClientExample() {
    }

    /**
     * Starts a local HTTP server on a free port with three endpoints.
     * <ul>
     *   <li>{@code GET /hello?name=X} answers {@code Hello, X} (text/plain)</li>
     *   <li>{@code POST /echo} answers the request body upper-cased, plus an {@code X-Length} header</li>
     *   <li>anything else answers 404</li>
     * </ul>
     *
     * @return the running server; call {@code stop(0)} when done
     */
    public static HttpServer startServer() {
        try {
            // Port 0 = "any free port"; binding to the loopback address keeps it local-only.
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", HttpClientExample::handle);
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The base URI ({@code http://127.0.0.1:PORT}) of a server started by {@link #startServer()}. */
    public static URI baseUri(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** Server-side handler: plain JDK code, kept tiny so the client side stays the focus. */
    private static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        int status;
        String body;
        if (path.equals("/hello") && method.equals("GET")) {
            String query = exchange.getRequestURI().getQuery(); // already decoded, e.g. "name=Ada"
            String name = query != null && query.startsWith("name=") ? query.substring(5) : "stranger";
            status = 200;
            body = "Hello, " + name;
        } else if (path.equals("/echo") && method.equals("POST")) {
            // InputStream.readAllBytes (Java 9) reads the whole request body.
            String sent = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            status = 200;
            body = sent.toUpperCase(Locale.ROOT);
            exchange.getResponseHeaders().add("X-Length", Integer.toString(sent.length()));
        } else {
            status = 404;
            body = "no route for " + method + " " + path;
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /**
     * Builds the client used by every example.
     *
     * <p>One client should be created and reused: it owns a connection pool and threads.
     */
    public static HttpClient newClient() {
        return HttpClient.newBuilder()
                // HTTP/2 is the default; the JDK's simple server only speaks HTTP/1.1, so ask for
                // that directly instead of letting the client try an h2c upgrade first.
                .version(HttpClient.Version.HTTP_1_1)
                // Ignore any system-wide proxy settings: these calls go to 127.0.0.1.
                .proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /**
     * Synchronous GET: {@code send} blocks until the whole body has arrived.
     *
     * @throws IOException          if the connection fails
     * @throws InterruptedException if the calling thread is interrupted while waiting
     */
    public static HttpResponse<String> get(HttpClient client, URI uri) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .GET() // the default method, written out for clarity
                .timeout(Duration.ofSeconds(10)) // until the response headers arrive; not for reading the body
                .header("Accept", "text/plain")
                .build();
        // BodyHandlers.ofString() decodes the body with the charset from Content-Type.
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Asynchronous GET: returns at once; the future completes with the body text.
     *
     * <p>{@code thenApply(HttpResponse::body)} turns the response future into a body future,
     * the usual idiom when only the body is needed.
     */
    public static CompletableFuture<String> getAsync(HttpClient client, URI uri) {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).build();
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(HttpResponse::body);
    }

    /**
     * Fires all GETs at once and waits for all of them; results keep the order of {@code uris}.
     *
     * <p>This is the main reason to use {@code sendAsync}: N requests in flight together cost
     * roughly the time of the slowest one, not the sum.
     */
    public static List<String> getAll(HttpClient client, List<URI> uris) {
        List<CompletableFuture<String>> futures = uris.stream()
                .map(uri -> getAsync(client, uri))
                .collect(Collectors.toList());
        // join() each future in list order, so the result order does not depend on timing.
        return futures.stream().map(CompletableFuture::join).collect(Collectors.toList());
    }

    /**
     * POST with a String body: {@code BodyPublishers.ofString} sets Content-Length for us.
     *
     * @throws IOException          if the connection fails
     * @throws InterruptedException if the calling thread is interrupted while waiting
     */
    public static HttpResponse<String> post(HttpClient client, URI uri, String body)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "text/plain; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** Prints the walkthrough; deterministic (the random port is never printed). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11, JEP 321] java.net.http.HttpClient");
        HttpServer server = startServer();
        try {
            HttpClient client = newClient();
            URI base = baseUri(server);

            HttpResponse<String> hello = get(client, base.resolve("/hello?name=Ada"));
            out.println("sync GET /hello -> " + hello.statusCode() + " " + hello.body()
                    + " (version " + hello.version() + ")");
            out.println("Content-Type header: " + hello.headers().firstValue("Content-Type").orElse("?"));

            String async = getAsync(client, base.resolve("/hello?name=Async")).join();
            out.println("async GET /hello -> " + async);

            List<String> all = getAll(client, List.of(
                    base.resolve("/hello?name=one"), base.resolve("/hello?name=two"), base.resolve("/hello?name=three")));
            out.println("3 requests in parallel -> " + all);

            HttpResponse<String> echo = post(client, base.resolve("/echo"), "java 11");
            out.println("POST /echo -> " + echo.statusCode() + " " + echo.body()
                    + " X-Length=" + echo.headers().firstValue("X-Length").orElse("?"));

            // A 404 is NOT an exception: the client hands back whatever status the server sent.
            HttpResponse<String> missing = get(client, base.resolve("/missing"));
            out.println("GET /missing -> " + missing.statusCode() + " " + missing.body());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } finally {
            server.stop(0); // 0 = do not wait for open exchanges to finish
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
