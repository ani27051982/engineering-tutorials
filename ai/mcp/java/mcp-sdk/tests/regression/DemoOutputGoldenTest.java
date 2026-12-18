package regression;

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
import support.Golden;

/**
 * Pins what each lesson's demo prints, so the READMEs stay true and nondeterminism (map order,
 * notification order, ports, session ids) is caught the moment it creeps in.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DemoOutputGoldenTest {

    @BeforeAll
    static void quiet() {
        Fixtures.quiet();
    }

    @Test
    void lesson01RawJsonRpcTranscript() {
        Golden.assertLinesMatch("lesson01_transcript.txt", FirstServerDemo.transcript());
    }

    @Test
    void lesson02Client() {
        Golden.assertLinesMatch("lesson02_client.txt", ClientDemo.walkthrough());
    }

    @Test
    void lesson03Stdio() {
        Golden.assertLinesMatch("lesson03_stdio.txt", StdioTransportDemo.run());
    }

    @Test
    void lesson03Http() {
        Golden.assertLinesMatch("lesson03_http.txt", HttpTransportDemo.run());
    }

    @Test
    void lesson04AdvancedFeatures() {
        Golden.assertLinesMatch("lesson04_advanced.txt", AdvancedFeaturesDemo.run());
    }

    @Test
    void lesson05Security() {
        Golden.assertLinesMatch("lesson05_http_security.txt", SecurityDemo.httpSecurity());
        Golden.assertLinesMatch("lesson05_tool_poisoning.txt", SecurityDemo.toolPoisoning());
    }

    @Test
    void lesson06Agent() {
        Golden.assertLinesMatch("lesson06_agent.txt", AgentDemo.run());
    }
}
