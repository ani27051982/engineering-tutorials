package regression;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.lesson01_firstserver.FirstServerDemo;
import com.tutorials.mcp.lesson02_client.ClientDemo;
import com.tutorials.mcp.lesson03_transports.HttpTransportDemo;
import com.tutorials.mcp.lesson03_transports.StdioTransportDemo;
import com.tutorials.mcp.lesson04_advancedfeatures.AdvancedFeaturesDemo;
import com.tutorials.mcp.lesson05_security.SecurityDemo;
import com.tutorials.mcp.lesson06_mcpwithagent.AgentDemo;

import support.Fixtures;

/**
 * Runs every lesson's {@code main} exactly as {@code make run-all} does and checks what it prints:
 * the lesson's title line, then the same lines the demo golden files pin.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DemoMainTest {

    private static final Path GOLDEN = Path.of("tests", "regression", "golden");

    @BeforeAll
    static void quiet() {
        Fixtures.quiet();
    }

    private static String stdoutOf(Consumer<String[]> main) {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
            System.setOut(capture);
            main.accept(new String[0]);
        } finally {
            System.setOut(original);
        }
        return buffer.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String golden(String fileName) {
        try {
            return Files.readString(GOLDEN.resolve(fileName), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void lesson01PrintsTheTitleThenTheTranscript() {
        assertThat(stdoutOf(FirstServerDemo::main)).isEqualTo(
                "Lesson 01: an MCP server is a JSON-RPC 2.0 peer (stdio framing, in-process pipes)\n"
                        + golden("lesson01_transcript.txt"));
    }

    @Test
    void lesson02PrintsTheTitleThenTheWalkthrough() {
        assertThat(stdoutOf(ClientDemo::main)).isEqualTo(
                "Lesson 02: an MCP client, start to finish (in-process transport)\n" + golden("lesson02_client.txt"));
    }

    @Test
    void lesson03StdioPrintsTheTitleThenTheRun() {
        assertThat(stdoutOf(StdioTransportDemo::main)).isEqualTo(
                "Lesson 03a: stdio transport, server in a child JVM\n" + golden("lesson03_stdio.txt"));
    }

    @Test
    void lesson03HttpPrintsTheTitleThenTheRun() {
        assertThat(stdoutOf(HttpTransportDemo::main)).isEqualTo(
                "Lesson 03b: Streamable HTTP transport (embedded Tomcat on 127.0.0.1, free port)\n"
                        + golden("lesson03_http.txt"));
    }

    @Test
    void lesson04PrintsTheTitleThenTheRun() {
        assertThat(stdoutOf(AdvancedFeaturesDemo::main)).isEqualTo(
                "Lesson 04: sampling, elicitation, progress and logging\n" + golden("lesson04_advanced.txt"));
    }

    @Test
    void lesson05PrintsBothPartsWithTheirTitles() {
        assertThat(stdoutOf(SecurityDemo::main)).isEqualTo(
                "Lesson 05a: authentication, scopes and input validation over HTTP\n"
                        + golden("lesson05_http_security.txt")
                        + "Lesson 05b: tool poisoning and pinning against an untrusted server\n"
                        + golden("lesson05_tool_poisoning.txt"));
    }

    @Test
    void lesson06PrintsTheTitleThenTheAgentRun() {
        assertThat(stdoutOf(AgentDemo::main)).isEqualTo(
                "Lesson 06: an agent loop over MCP tools (deterministic stand-in model)\n" + golden("lesson06_agent.txt"));
    }
}
