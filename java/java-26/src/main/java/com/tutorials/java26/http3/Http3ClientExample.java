package com.tutorials.java26.http3;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpOption;
import java.net.http.HttpOption.Http3DiscoveryMode;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;

/**
 * HTTP/3 for the HTTP Client API (JEP 517, Java 26), plus the new
 * {@code BodyPublishers.ofFileChannel} upload of a file region.
 *
 * <p>The problem it solves: HTTP/3 runs over QUIC (UDP) instead of TCP, which removes TCP's
 * head-of-line blocking, makes connection set-up faster and survives network changes (Wi-Fi to
 * mobile). A third of the web already speaks it, but {@code java.net.http.HttpClient} stopped at
 * HTTP/2. Java 26 adds it, opt-in:
 * <ul>
 *   <li>{@code HttpClient.Version.HTTP_3}, on the client ({@code newBuilder().version(HTTP_3)})
 *       or on one request ({@code HttpRequest.newBuilder().version(HTTP_3)}); HTTP/2 stays the
 *       default;</li>
 *   <li>a server cannot be known in advance to speak HTTP/3, so the request option
 *       {@link HttpOption#H3_DISCOVERY} picks how to find out: {@code ANY} (try QUIC and TCP,
 *       use what connects first), {@code ALT_SVC} (use HTTP/3 only after the server advertised
 *       it in an {@code Alt-Svc} header) or {@code HTTP_3_URI_ONLY} (HTTP/3 or fail);</li>
 *   <li>when HTTP/3 is only preferred, the client falls back to HTTP/2 and then HTTP/1.1, so
 *       the same code works against every server; {@code response.version()} tells you what
 *       was used;</li>
 *   <li>HTTP/3 always uses TLS, so an {@code http://} URI never uses it.</li>
 * </ul>
 * The demo talks to a local plain-HTTP {@link HttpServer} (no network, no TLS), so it shows the
 * API and the fallback; a real HTTP/3 exchange needs an HTTPS server that speaks QUIC.
 *
 * @author Animesh Kumar Dubey
 */
public final class Http3ClientExample {

    private Http3ClientExample() {
    }

    /**
     * Starts a local server: {@code /hello} answers "hello", {@code /upload} answers with the
     * number of bytes it received.
     *
     * @return the started server (stop it when done)
     */
    public static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/hello", exchange -> {
                byte[] body = "hello".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.createContext("/upload", exchange -> {
                byte[] received;
                try (InputStream in = exchange.getRequestBody()) {
                    received = in.readAllBytes();
                }
                byte[] body = ("received " + received.length + " bytes: "
                        + new String(received, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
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
     * A client that prefers HTTP/3 for every request.
     *
     * @return the client
     */
    public static HttpClient http3Client() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_3)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    /**
     * A request that prefers HTTP/3 and only switches to it after the server advertised it.
     *
     * @param uri the target
     * @return the request
     */
    public static HttpRequest http3Request(URI uri) {
        return HttpRequest.newBuilder(uri)
                .version(HttpClient.Version.HTTP_3)
                .setOption(HttpOption.H3_DISCOVERY, Http3DiscoveryMode.ALT_SVC)
                .timeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * Sends a request that prefers HTTP/3 and reports the protocol actually used.
     *
     * @param client the client
     * @param uri the target
     * @return "version body"
     * @throws IOException on I/O failure
     * @throws InterruptedException if interrupted
     */
    public static String fetch(HttpClient client, URI uri) throws IOException, InterruptedException {
        HttpResponse<String> response = client.send(http3Request(uri), HttpResponse.BodyHandlers.ofString());
        return response.version() + " " + response.body();
    }

    /**
     * Uploads only a region of a file (new in Java 26: {@code BodyPublishers.ofFileChannel}),
     * e.g. one chunk of a resumable upload, without copying it into memory first.
     *
     * @param client the client
     * @param uri the upload endpoint
     * @param file the file
     * @param offset first byte to send
     * @param length number of bytes to send
     * @return the server's answer
     * @throws IOException on I/O failure
     * @throws InterruptedException if interrupted
     */
    public static String uploadRegion(HttpClient client, URI uri, Path file, long offset, long length)
            throws IOException, InterruptedException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .POST(HttpRequest.BodyPublishers.ofFileChannel(channel, offset, length))
                    .build();
            return client.send(request, HttpResponse.BodyHandlers.ofString()).body();
        }
    }

    /**
     * Prints the walkthrough against a local server.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== HTTP/3 for the HTTP Client API (JEP 517, Java 26) ==");
        HttpServer server = startServer();
        try (HttpClient client = http3Client()) {
            URI base = baseUri(server);
            HttpRequest request = http3Request(base.resolve("/hello"));
            out.println("client preferred version: " + client.version());
            out.println("request version: " + request.version().orElseThrow()
                    + ", H3_DISCOVERY option: " + request.getOption(HttpOption.H3_DISCOVERY).orElseThrow());
            out.println("http:// request answered with: " + fetch(client, base.resolve("/hello"))
                    + "  (HTTP/3 needs TLS + QUIC, so the client fell back)");
            Path file = Files.createTempFile("tutorial-upload", ".txt");
            try {
                Files.writeString(file, "HEADER|payload-chunk|TRAILER");
                out.println("ofFileChannel(offset 7, length 13): " + uploadRegion(client, base.resolve("/upload"), file, 7, 13));
            } finally {
                Files.deleteIfExists(file);
            }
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
