package regression;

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

import support.Golden;
import support.Stdout;

/**
 * Every lesson's demo output, byte for byte. These are what the READMEs quote, so a diff here
 * means a README may be out of date too.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("regression")
class DemoTranscriptsTest {

    private static final String[] NO_ARGS = new String[0];

    @Test
    void lesson01() {
        Golden.assertMatches("demo-01-chat-and-streaming.txt", Stdout.capture(() -> ChatAndStreamingDemo.main(NO_ARGS)));
    }

    @Test
    void lesson02() {
        Golden.assertMatches("demo-02-ai-services.txt", Stdout.capture(() -> AiServicesDemo.main(NO_ARGS)));
    }

    @Test
    void lesson03() {
        Golden.assertMatches("demo-03-structured-output.txt", Stdout.capture(() -> StructuredOutputDemo.main(NO_ARGS)));
    }

    @Test
    void lesson04() {
        Golden.assertMatches("demo-04-tools.txt", Stdout.capture(() -> ToolsDemo.main(NO_ARGS)));
    }

    @Test
    void lesson05() {
        Golden.assertMatches("demo-05-chat-memory.txt", Stdout.capture(() -> ChatMemoryDemo.main(NO_ARGS)));
    }

    @Test
    void lesson06() {
        Golden.assertMatches("demo-06-rag.txt", Stdout.capture(() -> RagDemo.main(NO_ARGS)));
    }

    @Test
    void lesson07() {
        Golden.assertMatches("demo-07-advanced-rag.txt", Stdout.capture(() -> AdvancedRagDemo.main(NO_ARGS)));
    }

    @Test
    void lesson08() {
        Golden.assertMatches("demo-08-agents-and-mcp.txt", Stdout.capture(() -> AgentsAndMcpDemo.main(NO_ARGS)));
    }

    @Test
    void lesson09() {
        Golden.assertMatches("demo-09-guardrails.txt", Stdout.capture(() -> GuardrailsDemo.main(NO_ARGS)));
    }
}
