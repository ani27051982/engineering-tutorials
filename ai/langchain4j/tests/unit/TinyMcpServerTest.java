package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import mcpserver.TinyMcpServerProbe;

/**
 * Lesson 08, MCP half: the test MCP server's JSON-RPC answers, checked in-process (the
 * integration suite drives it as a real child process).
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class TinyMcpServerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode call(String request) throws Exception {
        return TinyMcpServerProbe.handle(JSON.readTree(request));
    }

    @Test
    void initializeAdvertisesToolsAndEchoesTheId() throws Exception {
        JsonNode response = call("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"initialize\",\"params\":{}}");
        assertThat(response.get("id").asInt()).isEqualTo(7);
        assertThat(response.at("/result/protocolVersion").asText()).isEqualTo("2025-11-25");
        assertThat(response.at("/result/capabilities/tools").isObject()).isTrue();
    }

    @Test
    void toolsListDescribesBothTools() throws Exception {
        JsonNode tools = call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").at("/result/tools");
        assertThat(tools).hasSize(2);
        assertThat(tools.findValuesAsText("name")).containsExactlyInAnyOrder("stock_level", "shipping_quote");
    }

    @Test
    void toolCallReturnsTextContent() throws Exception {
        JsonNode result = call("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"shipping_quote\",\"arguments\":{\"country\":\"Norway\",\"weightKg\":2}}}")
                .get("result");
        assertThat(result.at("/content/0/text").asText()).isEqualTo("Shipping to Norway costs 22.00 EUR");
        assertThat(result.get("isError").asBoolean()).isFalse();
    }

    @Test
    void applicationErrorsAreResultsFlaggedIsError() throws Exception {
        JsonNode result = call("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"stock_level\",\"arguments\":{\"sku\":\"NOPE\"}}}").get("result");
        assertThat(result.get("isError").asBoolean()).isTrue();
    }

    @Test
    void unknownMethodsAndToolsAreProtocolErrors() throws Exception {
        assertThat(call("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"resources/list\"}").at("/error/code").asInt())
                .isEqualTo(-32601);
        assertThat(call("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"x\"}}")
                .at("/error/code").asInt()).isEqualTo(-32602);
    }

    @Test
    void aLineThatIsNotJsonIsAnsweredAndTheServerGoesOn() throws Exception {
        // It used to end the process: the next request of the same client got no answer.
        List<String> answers = TinyMcpServerProbe.serve("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":",
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}");
        assertThat(answers).hasSize(2);
        assertThat(JSON.readTree(answers.get(0)).at("/error/code").asInt()).isEqualTo(-32700);
        assertThat(JSON.readTree(answers.get(0)).get("id").isNull()).isTrue();
        assertThat(JSON.readTree(answers.get(1)).get("id").asInt()).isEqualTo(2);
    }
}
