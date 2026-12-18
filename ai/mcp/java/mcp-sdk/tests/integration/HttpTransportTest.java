package integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.fakes.FakeSamplingModel;
import com.tutorials.mcp.lesson02_client.CatalogueClient;
import com.tutorials.mcp.lesson03_transports.HttpCatalogueServer;
import com.tutorials.mcp.lesson03_transports.HttpTransportDemo;
import com.tutorials.mcp.lesson04_advancedfeatures.AdvancedCatalogueServer;
import com.tutorials.mcp.support.Await;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import support.Fixtures;

/**
 * Lessons 03 and 04 over a real Streamable HTTP server (embedded Tomcat on a free local port).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpTransportTest {

    private final BookCatalogue catalogue = new BookCatalogue();
    private HttpCatalogueServer server;

    @BeforeEach
    void start() {
        Fixtures.quiet();
        server = HttpCatalogueServer.start(catalogue);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void twoClientsHaveTwoSessionsButShareServerState() {
        McpSyncClient first = HttpTransportDemo.connect(server.baseUrl());
        McpSyncClient second = HttpTransportDemo.connect(server.baseUrl());
        try {
            new CatalogueClient(first).reserve("B004", "M-1");
            var again = second.callTool(CallToolRequest.builder("reserve_book")
                    .arguments(Map.of("book_id", "B004", "member_id", "M-2")).build());
            assertThat(again.isError()).isTrue();
            assertThat(new CatalogueClient(second).searchBooks("gibson", 5).get(0).available()).isFalse();
        } finally {
            first.closeGracefully();
            second.closeGracefully();
        }
    }

    @Test
    void sessionsAreHeaderBasedAndEndWithDelete() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        URI endpoint = URI.create(server.baseUrl() + HttpCatalogueServer.ENDPOINT);
        HttpResponse<String> init = http.send(post(endpoint, """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",\
                "capabilities":{},"clientInfo":{"name":"raw","version":"1"}}}""", null),
                HttpResponse.BodyHandlers.ofString());
        assertThat(init.statusCode()).isEqualTo(200);
        String session = init.headers().firstValue("Mcp-Session-Id").orElseThrow();

        String list = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";
        assertThat(http.send(post(endpoint, list, null), HttpResponse.BodyHandlers.ofString()).statusCode())
                .isEqualTo(400);
        assertThat(http.send(post(endpoint, list, "not-a-session"), HttpResponse.BodyHandlers.ofString())
                .statusCode()).isEqualTo(404);
        HttpResponse<String> listed = http.send(post(endpoint, list, session), HttpResponse.BodyHandlers.ofString());
        assertThat(listed.statusCode()).isEqualTo(200);
        assertThat(listed.body()).contains("search_books");

        assertThat(http.send(HttpRequest.newBuilder(endpoint).DELETE().header("Mcp-Session-Id", session).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
        assertThat(http.send(post(endpoint, list, session), HttpResponse.BodyHandlers.ofString()).statusCode())
                .isEqualTo(404);
    }

    @Test
    void serverToClientRequestsWorkOverHttp() {
        server.close();
        var transport = HttpCatalogueServer.transportBuilder().build();
        server = HttpCatalogueServer.start(transport, spec -> AdvancedCatalogueServer.build(spec, catalogue));
        List<String> progress = new CopyOnWriteArrayList<>();
        McpSyncClient client = McpClient.sync(HttpClientStreamableHttpTransport.builder(server.baseUrl())
                        .endpoint(HttpCatalogueServer.ENDPOINT).build())
                .requestTimeout(Duration.ofSeconds(10))
                .sampling(new FakeSamplingModel())
                .elicitation(r -> ElicitResult.builder(ElicitResult.Action.ACCEPT)
                        .content(Map.of("confirm", true, "branch", "Hilltop")).build())
                .progressConsumer(p -> progress.add(p.progress() + "/" + p.total()))
                .build();
        try {
            client.initialize();
            // Sampling and elicitation are server-to-client requests sent on the open SSE response stream.
            assertThat(CatalogueClient.text(client.callTool(CallToolRequest.builder("write_blurb")
                    .arguments(Map.of("book_id", "B004")).build()))).contains("Neuromancer").contains("fake-sampler-1");
            assertThat(CatalogueClient.text(client.callTool(CallToolRequest.builder("reserve_with_confirmation")
                    .arguments(Map.of("book_id", "B004", "member_id", "M-8")).build()))).endsWith("pickup at Hilltop");
            client.callTool(CallToolRequest.builder("reindex_catalogue").arguments(Map.of()).progressToken("p").build());
            assertThat(Await.until(() -> progress.size() == 6, Duration.ofSeconds(5))).isTrue();
            assertThat(progress.stream().sorted().toList()).startsWith("1.0/6.0").endsWith("6.0/6.0");
        } finally {
            client.closeGracefully();
        }
    }

    private static HttpRequest post(URI endpoint, String body, String session) {
        HttpRequest.Builder b = HttpRequest.newBuilder(endpoint)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (session != null) {
            b.header("Mcp-Session-Id", session);
        }
        return b.build();
    }
}
