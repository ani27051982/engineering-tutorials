package com.tutorials.mcp.lesson03_transports;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson02_client.CatalogueClient;
import com.tutorials.mcp.support.Quiet;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;

/**
 * Lesson 03 entry point (HTTP): the SDK client over Streamable HTTP, then the same endpoint poked
 * with a bare {@link HttpClient} to show the session header and the error a stateless caller gets.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpTransportDemo {

    private HttpTransportDemo() {
    }

    /**
     * An initialised SDK client for an HTTP server.
     *
     * @param baseUrl for example {@code http://127.0.0.1:54321}
     * @return the client
     */
    public static McpSyncClient connect(String baseUrl) {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(baseUrl)
                .endpoint(HttpCatalogueServer.ENDPOINT)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        McpSyncClient client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(10)).build();
        client.initialize();
        return client;
    }

    /**
     * Runs the demo.
     *
     * @return output lines (no ports or session ids, so the output is deterministic)
     */
    public static List<String> run() {
        List<String> out = new ArrayList<>();
        try (HttpCatalogueServer server = HttpCatalogueServer.start(new BookCatalogue())) {
            McpSyncClient client = connect(server.baseUrl());
            try {
                out.add("connected to " + client.getServerInfo().name() + " over Streamable HTTP at /mcp");
                new CatalogueClient(client).searchBooks("hyperion", 3).forEach(b -> out.add("found " + b.title()));
                out.add(new CatalogueClient(client).reserve("B006", "M-42"));
            } finally {
                client.closeGracefully(); // sends DELETE /mcp to end the session
            }
            out.addAll(rawHttp(server.baseUrl()));
        }
        return out;
    }

    /**
     * What the transport does under the hood, with plain HTTP.
     *
     * @param baseUrl server base URL
     * @return output lines
     */
    static List<String> rawHttp(String baseUrl) {
        List<String> out = new ArrayList<>();
        HttpClient http = HttpClient.newHttpClient();
        URI endpoint = URI.create(baseUrl + HttpCatalogueServer.ENDPOINT);
        String init = """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",\
                "capabilities":{},"clientInfo":{"name":"curl-like","version":"1"}}}""";
        try {
            HttpResponse<String> first = http.send(post(endpoint, init, null), HttpResponse.BodyHandlers.ofString());
            String session = first.headers().firstValue("Mcp-Session-Id").orElse(null);
            out.add("raw POST initialize -> " + first.statusCode() + ", Mcp-Session-Id present: " + (session != null)
                    + ", Content-Type: " + first.headers().firstValue("Content-Type").orElse("?").split(";")[0]);

            String list = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";
            HttpResponse<String> noSession = http.send(post(endpoint, list, null), HttpResponse.BodyHandlers.ofString());
            out.add("raw POST tools/list without the session header -> " + noSession.statusCode());

            HttpResponse<Void> delete = http.send(HttpRequest.newBuilder(endpoint).DELETE()
                    .header("Mcp-Session-Id", session).build(), HttpResponse.BodyHandlers.discarding());
            out.add("raw DELETE (end session) -> " + delete.statusCode());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        return out;
    }

    private static HttpRequest post(URI endpoint, String body, String session) {
        HttpRequest.Builder b = HttpRequest.newBuilder(endpoint)
                .header("Content-Type", "application/json")
                // The spec requires clients to accept both: the server picks JSON or an SSE stream.
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (session != null) {
            b.header("Mcp-Session-Id", session);
        }
        return b.build();
    }

    /**
     * Prints the demo.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        Quiet.logging();
        System.out.println("Lesson 03b: Streamable HTTP transport (embedded Tomcat on 127.0.0.1, free port)");
        run().forEach(System.out::println);
    }
}
