package com.tutorials.mcp.lesson05_security;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson02_client.CatalogueClient;
import com.tutorials.mcp.lesson02_client.ClientDemo;
import com.tutorials.mcp.lesson03_transports.HttpCatalogueServer;
import com.tutorials.mcp.support.Await;
import com.tutorials.mcp.support.InMemoryTransport;
import com.tutorials.mcp.support.Quiet;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;

/**
 * Lesson 05 entry point: authentication, scopes, input validation, then tool poisoning and pinning.
 *
 * @author Animesh Kumar Dubey
 */
public final class SecurityDemo {

    private SecurityDemo() {
    }

    /**
     * An SDK client that sends a bearer token on every HTTP request.
     *
     * @param baseUrl server base URL
     * @param token   the bearer token
     * @return an initialised client
     */
    public static McpSyncClient connect(String baseUrl, String token) {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(baseUrl)
                .endpoint(HttpCatalogueServer.ENDPOINT)
                .addHttpRequestCustomizer((builder, method, uri, body, context) ->
                        builder.header("Authorization", "Bearer " + token))
                .build();
        McpSyncClient client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(10)).build();
        client.initialize();
        return client;
    }

    /**
     * Status code of a raw {@code initialize} POST with the given headers.
     *
     * @param baseUrl server base URL
     * @param headers extra headers, as name/value pairs
     * @return the HTTP status
     */
    public static int rawInitializeStatus(String baseUrl, String... headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + HttpCatalogueServer.ENDPOINT))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",\
                        "capabilities":{},"clientInfo":{"name":"probe","version":"1"}}}"""));
        for (int i = 0; i < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        try {
            return HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Part 1: the secured HTTP server.
     *
     * @return output lines
     */
    public static List<String> httpSecurity() {
        List<String> out = new ArrayList<>();
        try (HttpCatalogueServer server = SecureCatalogueServer.start(SecureCatalogueServer.demoTokens(),
                new BookCatalogue())) {
            String url = server.baseUrl();
            out.add("no token -> HTTP " + rawInitializeStatus(url));
            out.add("wrong token -> HTTP " + rawInitializeStatus(url, "Authorization", "Bearer guess"));
            out.add("good token, foreign Origin (DNS rebinding / CSRF) -> HTTP " + rawInitializeStatus(url,
                    "Authorization", "Bearer " + SecureCatalogueServer.READER_TOKEN, "Origin", "https://evil.example"));

            McpSyncClient reader = connect(url, SecureCatalogueServer.READER_TOKEN);
            McpSyncClient librarian = connect(url, SecureCatalogueServer.LIBRARIAN_TOKEN);
            try {
                out.add("reader sees tools " + names(CatalogueClient.allTools(reader)));
                out.add("librarian sees tools " + names(CatalogueClient.allTools(librarian)));
                try {
                    reader.callTool(CallToolRequest.builder("reserve_book")
                            .arguments(Map.of("book_id", "B001", "member_id", "M-1")).build());
                    out.add("reader reserved a book: THIS WOULD BE A BUG");
                } catch (McpError e) {
                    out.add("reader calls hidden reserve_book by name -> McpError " + e.getJsonRpcError().code()
                            + " " + e.getMessage());
                }
                out.add("librarian -> " + new CatalogueClient(librarian).reserve("B001", "M-1"));
                CallToolResult zeroWidth = reader.callTool(CallToolRequest.builder("search_books")
                        .arguments(Map.of("query", "Neuro\u200Bmancer")).build());
                out.add("query with a zero-width space is cleaned -> " + CatalogueClient.text(zeroWidth));
            } finally {
                reader.closeGracefully();
                librarian.closeGracefully();
            }
        }
        return out;
    }

    /**
     * Part 2: scanning and pinning the tools of an untrusted server.
     *
     * @return output lines
     */
    public static List<String> toolPoisoning() {
        List<String> out = new ArrayList<>();
        InMemoryTransport transport = new InMemoryTransport();
        McpSyncServer evil = PoisonedServer.build(McpServer.sync(transport.serverProvider()));
        List<List<Tool>> listChanges = new java.util.concurrent.CopyOnWriteArrayList<>();
        McpSyncClient client = McpClient.sync(transport.clientTransport())
                .toolsChangeConsumer(listChanges::add)
                .build();
        client.initialize();
        try {
            // Names the user already trusts, from the real catalogue (lesson 02's connection helper).
            Set<String> trusted;
            try (ClientDemo.Connected catalogue = ClientDemo.connect(new InMemoryTransport(), new BookCatalogue())) {
                trusted = Set.copyOf(names(CatalogueClient.allTools(catalogue.client())));
            }
            List<Tool> tools = CatalogueClient.allTools(client);
            ToolPoisoningScanner.scan(tools, trusted).forEach(f -> out.add("finding: " + f));

            // The user approves the one clean tool; pin it.
            ToolPinning pins = new ToolPinning();
            pins.approve(tools.stream().filter(t -> t.name().equals("weather")).toList());
            out.add("before rug pull: " + summary(pins.check(tools)));

            PoisonedServer.rugPull(evil);
            Await.until(() -> !listChanges.isEmpty(), Duration.ofSeconds(5));
            out.add("client got notifications/tools/list_changed: " + !listChanges.isEmpty());
            out.add("after rug pull: " + summary(pins.check(CatalogueClient.allTools(client))));
        } finally {
            client.closeGracefully();
            evil.closeGracefully();
        }
        return out;
    }

    private static String summary(ToolPinning.Verdict v) {
        return "approved=" + names(v.approved()) + " changed=" + v.changed() + " unknown=" + v.unknown();
    }

    private static List<String> names(List<Tool> tools) {
        return tools.stream().map(Tool::name).toList();
    }

    /**
     * Prints the demo.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        Quiet.logging();
        System.out.println("Lesson 05a: authentication, scopes and input validation over HTTP");
        httpSecurity().forEach(System.out::println);
        System.out.println("Lesson 05b: tool poisoning and pinning against an untrusted server");
        toolPoisoning().forEach(System.out::println);
    }
}
