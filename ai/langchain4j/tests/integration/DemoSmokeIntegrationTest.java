package integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.lesson01_chatstreaming.ChatAndStreamingDemo;
import com.tutorials.langchain4j.lesson02_aiservices.AiServicesDemo;
import com.tutorials.langchain4j.lesson03_structuredoutput.StructuredOutputDemo;
import com.tutorials.langchain4j.lesson04_tools.ToolsDemo;
import com.tutorials.langchain4j.lesson05_chatmemory.ChatMemoryDemo;
import com.tutorials.langchain4j.lesson06_rag.RagDemo;
import com.tutorials.langchain4j.lesson07_advancedrag.AdvancedRagDemo;
import com.tutorials.langchain4j.lesson08_agentsmcp.AgentsAndMcpDemo;
import com.tutorials.langchain4j.lesson09_guardrails.GuardrailsDemo;

import support.Stdout;

/**
 * Every lesson's entry point runs to completion (what {@code make run-all} does), and prints its
 * headline result. The full transcripts are pinned by the regression suite.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("integration")
class DemoSmokeIntegrationTest {

    private static final String[] NO_ARGS = new String[0];

    @Test
    void lesson01() {
        assertThat(Stdout.capture(() -> ChatAndStreamingDemo.main(NO_ARGS))).contains("Paris is the capital of France.");
    }

    @Test
    void lesson02() {
        assertThat(Stdout.capture(() -> AiServicesDemo.main(NO_ARGS))).contains("Bonjour").contains("niahc");
    }

    @Test
    void lesson03() {
        assertThat(Stdout.capture(() -> StructuredOutputDemo.main(NO_ARGS))).contains("Ana Lima / ORDER / HIGH");
    }

    @Test
    void lesson04() {
        assertThat(Stdout.capture(() -> ToolsDemo.main(NO_ARGS))).contains("That is 105.71. (2 tool calls)");
    }

    @Test
    void lesson05() {
        assertThat(Stdout.capture(() -> ChatMemoryDemo.main(NO_ARGS))).contains("after restart:    Your name is Ana.");
    }

    @Test
    void lesson06() {
        assertThat(Stdout.capture(() -> RagDemo.main(NO_ARGS))).contains("[returns.txt#1]");
    }

    @Test
    void lesson07() {
        assertThat(Stdout.capture(() -> AdvancedRagDemo.main(NO_ARGS))).contains("advanced: A full service costs 129 EUR");
    }

    @Test
    void lesson08() {
        assertThat(Stdout.capture(() -> AgentsAndMcpDemo.main(NO_ARGS)))
                .contains("supervisor: Hi! Order A-1001")
                .contains("mcp tools:  [shipping_quote, stock_level]");
    }

    @Test
    void lesson09() {
        assertThat(Stdout.capture(() -> GuardrailsDemo.main(NO_ARGS))).contains("reprompted: Please check");
    }
}
