package regression;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.springmcp.demo.SpringMcpDemo;

import support.Golden;

/**
 * Pins the demo transcript: tool calls chosen, MCP results, and how tool errors reach the model.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class SpringDemoGoldenTest {

    @Test
    void transcript() {
        Golden.assertLinesMatch("demo_transcript.txt", SpringMcpDemo.run());
    }
}
