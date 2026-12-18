package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.fakes.FakeSamplingModel;
import com.tutorials.mcp.lesson02_client.CatalogueClient;
import com.tutorials.mcp.lesson04_advancedfeatures.AdvancedCatalogueServer;
import com.tutorials.mcp.lesson04_advancedfeatures.AdvancedFeaturesDemo;
import com.tutorials.mcp.support.Await;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CreateMessageRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import io.modelcontextprotocol.spec.McpSchema.LoggingLevel;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.SamplingMessage;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import support.Fixtures;

/**
 * Lesson 04: sampling, elicitation, progress and logging over the in-memory transport.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AdvancedFeaturesTest {

    private static String call(AdvancedFeaturesDemo.Session s, String tool, Map<String, Object> args) {
        return CatalogueClient.text(s.client().callTool(CallToolRequest.builder(tool).arguments(args).build()));
    }

    @Test
    void samplingUsesTheClientsModelWithLeastPrivilege() {
        try (var s = AdvancedFeaturesDemo.open(AdvancedFeaturesDemo.CONFIRMING_USER)) {
            assertThat(call(s, "write_blurb", Map.of("book_id", "B001")))
                    .isEqualTo("\"Dune\": a classic that rewards every reader who picks it up. [model: fake-sampler-1]");
            CreateMessageRequest seen = s.sampler().requests().get(0);
            assertThat(seen.includeContext()).isEqualTo(CreateMessageRequest.ContextInclusionStrategy.NONE);
            assertThat(seen.maxTokens()).isEqualTo(80);
        }
    }

    @Test
    void hostPolicyRefusesGreedySamplingRequests() {
        FakeSamplingModel model = new FakeSamplingModel();
        var message = SamplingMessage.builder(Role.USER, TextContent.builder("hi").build()).build();
        assertThatThrownBy(() -> model.apply(CreateMessageRequest.builder(List.of(message), 50)
                .includeContext(CreateMessageRequest.ContextInclusionStrategy.ALL_SERVERS).build()))
                .isInstanceOf(McpError.class).hasMessageContaining("other servers");
        assertThatThrownBy(() -> model.apply(CreateMessageRequest.builder(List.of(message), 10_000).build()))
                .isInstanceOf(McpError.class).hasMessageContaining("maxTokens");
    }

    @Test
    void elicitationAcceptDeclineAndCancel() {
        try (var s = AdvancedFeaturesDemo.open(AdvancedFeaturesDemo.CONFIRMING_USER)) {
            assertThat(call(s, "reserve_with_confirmation", Map.of("book_id", "B004", "member_id", "M-9")))
                    .endsWith("pickup at Riverside");
            assertThat(s.elicitations()).containsExactly("Reserve \"Neuromancer\" for member M-9?");
        }
        try (var s = AdvancedFeaturesDemo.open(AdvancedFeaturesDemo.DECLINING_USER)) {
            assertThat(call(s, "reserve_with_confirmation", Map.of("book_id", "B004", "member_id", "M-9")))
                    .isEqualTo("The user declined the reservation.");
        }
        try (var s = AdvancedFeaturesDemo.open(r -> ElicitResult.builder(ElicitResult.Action.CANCEL).build())) {
            assertThat(call(s, "reserve_with_confirmation", Map.of("book_id", "B004", "member_id", "M-9")))
                    .contains("dismissed");
        }
    }

    @Test
    void serverValidatesTheElicitedAnswerToo() {
        try (var s = AdvancedFeaturesDemo.open(r -> ElicitResult.builder(ElicitResult.Action.ACCEPT)
                .content(Map.of("confirm", true, "branch", "Mars")).build())) {
            assertThatThrownBy(() -> s.client().callTool(CallToolRequest.builder("reserve_with_confirmation")
                    .arguments(Map.of("book_id", "B004", "member_id", "M-9")).build()))
                    .isInstanceOf(McpError.class);
        }
    }

    @Test
    void toolsDegradeWhenTheClientLacksTheCapability() {
        try (Fixtures.Pair p = Fixtures.connect(spec -> AdvancedCatalogueServer.build(spec, new BookCatalogue()))) {
            var blurb = p.client().callTool(CallToolRequest.builder("write_blurb").arguments(Map.of("book_id", "B001"))
                    .build());
            assertThat(blurb.isError()).isTrue();
            assertThat(CatalogueClient.text(blurb)).contains("supports sampling");
        }
    }

    @Test
    @SuppressWarnings("deprecation") // logging is deprecated from protocol 2026-07-28
    void progressNeedsATokenAndLoggingHonoursTheClientLevel() {
        try (var s = AdvancedFeaturesDemo.open(AdvancedFeaturesDemo.CONFIRMING_USER)) {
            s.client().setLoggingLevel(LoggingLevel.ERROR);
            s.client().callTool(CallToolRequest.builder("reindex_catalogue").arguments(Map.of())
                    .progressToken("t-1").build());
            assertThat(Await.until(() -> s.notifications().size() >= 6, Duration.ofSeconds(5))).isTrue();
            // Order by progress value, not arrival: sync-client consumers run on separate workers.
            assertThat(s.notifications().stream().sorted().toList()).containsExactly(
                    "progress 1/6 Indexed Dune", "progress 2/6 Indexed Foundation", "progress 3/6 Indexed The Hobbit",
                    "progress 4/6 Indexed Neuromancer", "progress 5/6 Indexed The Left Hand of Darkness",
                    "progress 6/6 Indexed Hyperion");
        }
    }
}
