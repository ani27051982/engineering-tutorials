package com.tutorials.java18.simplewebserver;

import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpHandlers;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.Request;
import com.sun.net.httpserver.SimpleFileServer;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * JEP 408 (Standard in Java 18): a minimal static-file web server, as a tool and as an API.
 *
 * <p>The problem: to look at a folder of HTML files or to give a test something to download,
 * developers reached for Python's {@code http.server}, a node package or a full servlet
 * container. Java 18 ships its own, in two forms:
 * <ul>
 *   <li>the {@code jwebserver} command-line tool ({@code jwebserver -p 8000 -d /abs/dir}),
 *       which serves the current folder on 127.0.0.1:8000 by default;</li>
 *   <li>the {@link SimpleFileServer} API in the {@code jdk.httpserver} module, which builds the
 *       same server (or just its file handler) inside your program, as done here.</li>
 * </ul>
 * It only serves files: GET and HEAD, HTTP/1.1, no HTTPS, no uploads, no cache control. That is the
 * point: it is for prototyping, testing and teaching, not for production.
 *
 * <p>Java 18 also added small helpers to the same module, shown in {@link #greetingServer}:
 * {@link HttpHandlers#of} (a canned response), {@link HttpHandlers#handleOrElse} (route on a
 * predicate), {@link Filter#adaptRequest} (rewrite the request before the handler sees it) and
 * {@link Headers#of}. On the client side, {@code HttpRequest.Builder.HEAD()} is new in 18 too.
 *
 * @author Animesh Kumar Dubey
 */
public final class SimpleWebServerExample {

    private SimpleWebServerExample() {
    }

    /**
     * Starts a file server for {@code root} on the loopback address and an ephemeral port
     * (port 0 lets the OS pick a free one, so tests never clash). The caller must stop it.
     *
     * @param root folder to serve; must be an absolute path to an existing directory
     */
    public static HttpServer startFileServer(Path root) {
        // OutputLevel.NONE: no access log on stdout (INFO / VERBOSE would print one line per request).
        HttpServer server = SimpleFileServer.createFileServer(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), root,
                SimpleFileServer.OutputLevel.NONE);
        server.start();
        return server;
    }

    /**
     * A tiny "API" server made only from Java 18 helper handlers: {@code GET /hello} answers
     * with a fixed text, every other request gets 404. A filter adds a request header that the
     * route predicate reads, to show {@link Filter#adaptRequest}.
     */
    public static HttpServer greetingServer() {
        try {
            // HttpHandlers.of(status, headers, body): a handler that always sends this response.
            HttpHandler hello = HttpHandlers.of(200,
                    Headers.of("Content-Type", "text/plain; charset=UTF-8"), "Hello from Java 18");
            HttpHandler notFound = HttpHandlers.of(404, Headers.of(), "");
            // handleOrElse(predicate, handler, fallback): a one-line router.
            HttpHandler router = HttpHandlers.handleOrElse(
                    request -> request.getRequestURI().getPath().equals("/hello")
                            && "true".equals(request.getRequestHeaders().getFirst("X-Tutorial")),
                    hello, notFound);
            // adaptRequest: change the request the handler sees (here: add a header).
            Filter addHeader = Filter.adaptRequest("Add X-Tutorial header",
                    (Request request) -> request.with("X-Tutorial", List.of("true")));
            // Java 18 also added this HttpServer.create overload: address, backlog, path, handler, filters.
            HttpServer server = HttpServer.create(
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0, "/", router, addHeader);
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Base URI ({@code http://127.0.0.1:<port>}) of a started server. */
    public static URI baseUri(HttpServer server) {
        InetSocketAddress address = server.getAddress();
        return URI.create("http://" + address.getAddress().getHostAddress() + ":" + address.getPort());
    }

    /** Sends {@code GET base + path} and returns the response (body decoded as UTF-8). */
    public static HttpResponse<String> get(HttpClient client, URI base, String path) {
        return send(client, HttpRequest.newBuilder(base.resolve(path)).GET().build());
    }

    /** Sends {@code HEAD base + path}: {@code HttpRequest.Builder.HEAD()} is new in Java 18. */
    public static HttpResponse<String> head(HttpClient client, URI base, String path) {
        return send(client, HttpRequest.newBuilder(base.resolve(path)).HEAD().build());
    }

    /** Sends {@code POST}, which the read-only file server refuses with 405. */
    public static HttpResponse<String> post(HttpClient client, URI base, String path) {
        return send(client, HttpRequest.newBuilder(base.resolve(path))
                .POST(HttpRequest.BodyPublishers.ofString("x")).build());
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest request) {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Creates a small site (index.html, notes.txt, docs/guide.txt) in a new temp folder. */
    public static Path createSampleSite() {
        try {
            Path root = Files.createTempDirectory("jwebserver-demo");
            Files.writeString(root.resolve("index.html"), "<h1>Java 18 site</h1>");
            Files.writeString(root.resolve("notes.txt"), "served by SimpleFileServer");
            Files.createDirectory(root.resolve("docs"));
            Files.writeString(root.resolve("docs").resolve("guide.txt"), "nested file");
            return root;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Deletes a folder tree created by {@link #createSampleSite()}. */
    public static void deleteTree(Path root) {
        try (Stream<Path> paths = Files.walk(root)) {
            // Deepest paths first, so folders are empty when they are deleted.
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Prints the walkthrough: status codes, content types and bodies only (never the port). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 18, JEP 408] Simple Web Server (jwebserver / SimpleFileServer)");
        Path root = createSampleSite();
        HttpServer files = startFileServer(root);
        HttpServer api = greetingServer();
        HttpClient client = HttpClient.newHttpClient();
        try {
            URI base = baseUri(files);
            HttpResponse<String> index = get(client, base, "/");
            out.println("GET /           -> " + index.statusCode() + " " + contentType(index) + " " + index.body());
            HttpResponse<String> notes = get(client, base, "/notes.txt");
            out.println("GET /notes.txt  -> " + notes.statusCode() + " " + contentType(notes) + " " + notes.body());
            HttpResponse<String> nested = get(client, base, "/docs/guide.txt");
            out.println("GET /docs/guide.txt -> " + nested.statusCode() + " " + nested.body());
            HttpResponse<String> missing = get(client, base, "/missing.txt");
            out.println("GET /missing.txt -> " + missing.statusCode());
            HttpResponse<String> head = head(client, base, "/notes.txt");
            out.println("HEAD /notes.txt -> " + head.statusCode() + " body length " + head.body().length()
                    + ", Content-Length " + head.headers().firstValue("Content-Length").orElse("?"));
            HttpResponse<String> post = post(client, base, "/notes.txt");
            out.println("POST /notes.txt -> " + post.statusCode() + " (the server is read-only)");

            URI apiBase = baseUri(api);
            HttpResponse<String> hello = get(client, apiBase, "/hello");
            out.println("HttpHandlers.of + handleOrElse + Filter.adaptRequest: GET /hello -> "
                    + hello.statusCode() + " " + hello.body());
            out.println("GET /other -> " + get(client, apiBase, "/other").statusCode());
        } finally {
            // stop(0): close at once; the demo has no requests in flight any more.
            files.stop(0);
            api.stop(0);
            deleteTree(root);
        }
    }

    private static String contentType(HttpResponse<?> response) {
        return response.headers().firstValue("Content-Type").orElse("(none)");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
