package integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import com.tutorials.mcp.lesson02_client.CatalogueClient;
import com.tutorials.mcp.lesson03_transports.StdioTransportDemo;
import com.tutorials.mcp.lesson06_mcpwithagent.AgentLoop;
import com.tutorials.mcp.lesson06_mcpwithagent.McpToolBridge;
import com.tutorials.mcp.fakes.FakeLibrarianModel;
import com.tutorials.mcp.support.Await;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import support.Fixtures;

/**
 * Lessons 03 and 06 against a real server in a child JVM, spoken to over its stdin and stdout.
 * One child for the whole class: starting a JVM costs about a second.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StdioTransportTest {

    private final List<String> stderr = new CopyOnWriteArrayList<>();
    private McpSyncClient client;

    @BeforeAll
    void startChild() {
        Fixtures.quiet();
        client = StdioTransportDemo.connect(stderr);
    }

    @AfterAll
    void stopChild() {
        client.closeGracefully();
    }

    @Test
    void handshakeAndDiscoveryWorkAcrossProcesses() {
        assertThat(client.getServerInfo().name()).isEqualTo("library-catalogue");
        assertThat(CatalogueClient.allTools(client)).extracting(t -> t.name())
                .containsExactly("search_books", "reserve_book");
        assertThat(client.listResourceTemplates().resourceTemplates()).extracting(t -> t.uriTemplate())
                .containsExactly("catalogue://books/{id}");
    }

    @Test
    void diagnosticsGoToStderrNeverStdout() {
        // If the child printed this to stdout instead, the client would fail to parse it as JSON-RPC.
        assertThat(Await.until(() -> !stderr.isEmpty(), Duration.ofSeconds(5))).isTrue();
        assertThat(stderr).anyMatch(line -> line.contains("stdio server starting"));
    }

    @Test
    void typedCallsAndErrorsSurviveTheProcessBoundary() {
        CatalogueClient catalogue = new CatalogueClient(client);
        assertThat(catalogue.searchBooks("tolkien", 5)).extracting(b -> b.id()).containsExactly("B003");
        assertThat(catalogue.book("B004").author()).isEqualTo("William Gibson");
        var failed = client.callTool(CallToolRequest.builder("reserve_book")
                .arguments(Map.of("book_id", "B005", "member_id", "M-1")).build());
        assertThat(failed.isError()).isTrue();
        assertThat(CatalogueClient.text(failed)).isEqualTo("The Left Hand of Darkness is not available right now");
    }

    @Test
    void theAgentLoopDrivesTheChildProcess() {
        AgentLoop.Result r = new AgentLoop(new FakeLibrarianModel(), new McpToolBridge(client), 5, (s, c) -> true)
                .run("Find books by Simmons");
        assertThat(r.stopped()).isFalse();
        assertThat(r.answer()).contains("Hyperion");
    }
}
