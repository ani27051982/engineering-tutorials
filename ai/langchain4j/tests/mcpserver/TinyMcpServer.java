package mcpserver;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A tiny MCP server for lesson 08, shipped in test sources and started as a child process by the
 * stdio transport. It speaks just enough of the 2025-11-25 protocol: {@code initialize},
 * {@code notifications/initialized}, {@code ping}, {@code tools/list} and {@code tools/call}.
 *
 * <p>Transport rules worth knowing: one JSON-RPC message per line on stdout, and NOTHING else on
 * stdout. Any log line on stdout would corrupt the stream, so logs go to stderr.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class TinyMcpServer {

    static final String PROTOCOL_VERSION = "2025-11-25";

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Warehouse stock per SKU. */
    static final Map<String, Integer> STOCK = Map.of("AERO-HELMET", 14, "BEAM-800", 0, "GLOW-REAR", 52);

    /** Flat shipping rate per country, plus a per kilogram rate. */
    static final Map<String, Double> BASE_RATE = Map.of("Germany", 4.90, "Norway", 19.00, "Switzerland", 15.00);

    private TinyMcpServer() {
    }

    public static void main(String[] args) throws Exception {
        serve(new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)),
                new PrintStream(System.out, true, StandardCharsets.UTF_8));
    }

    /** Answers one message per line until the input ends. A broken line is answered, not fatal. */
    static void serve(BufferedReader in, PrintStream out) throws IOException {
        System.err.println("tiny-shop-mcp: started");
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode message;
            try {
                message = JSON.readTree(line);
            } catch (JsonProcessingException e) {
                // JSON-RPC 2.0: a parse error has id null, because the id could not be read.
                ObjectNode response = JSON.createObjectNode().put("jsonrpc", "2.0").putNull("id");
                error(response, -32700, "Parse error");
                out.println(JSON.writeValueAsString(response));
                continue;
            }
            if (!message.has("id") || message.get("id").isNull()) {
                continue; // a notification, such as notifications/initialized: no answer
            }
            if (!message.has("method")) {
                continue; // a response to something we never asked: ignore
            }
            ObjectNode response = handle(message);
            synchronized (out) {
                out.println(JSON.writeValueAsString(response));
            }
        }
        System.err.println("tiny-shop-mcp: stdin closed, exiting");
    }

    static ObjectNode handle(JsonNode request) {
        ObjectNode response = JSON.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", request.get("id"));
        String method = request.get("method").asText();
        JsonNode params = request.path("params");
        switch (method) {
            case "initialize" -> response.set("result", JSON.valueToTree(Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "capabilities", Map.of("tools", Map.of("listChanged", false)),
                    "serverInfo", Map.of("name", "tiny-shop-mcp", "version", "1.0.0"))));
            case "ping" -> response.set("result", JSON.createObjectNode());
            case "tools/list" -> response.set("result", JSON.valueToTree(Map.of("tools", tools())));
            case "tools/call" -> callTool(params, response);
            default -> error(response, -32601, "Method not found: " + method);
        }
        return response;
    }

    private static List<Map<String, Object>> tools() {
        return List.of(
                Map.of("name", "stock_level",
                        "description", "Returns how many units of a product the warehouse holds",
                        "inputSchema", Map.of("type", "object",
                                "properties", Map.of("sku", Map.of("type", "string",
                                        "description", "product SKU, for example AERO-HELMET")),
                                "required", List.of("sku"))),
                Map.of("name", "shipping_quote",
                        "description", "Quotes the shipping cost of a parcel to a country",
                        "inputSchema", Map.of("type", "object",
                                "properties", Map.of(
                                        "country", Map.of("type", "string", "description", "destination country"),
                                        "weightKg", Map.of("type", "number", "description", "parcel weight in kg")),
                                "required", List.of("country", "weightKg"))));
    }

    private static void callTool(JsonNode params, ObjectNode response) {
        String name = params.path("name").asText();
        JsonNode arguments = params.path("arguments");
        switch (name) {
            case "stock_level" -> {
                String sku = arguments.path("sku").asText();
                Integer units = STOCK.get(sku);
                if (units == null) {
                    // An application error: a normal result flagged isError, readable by the model.
                    result(response, "Unknown SKU " + sku, true);
                } else {
                    result(response, sku + ": " + units + " units in stock", false);
                }
            }
            case "shipping_quote" -> {
                String country = arguments.path("country").asText();
                Double base = BASE_RATE.get(country);
                if (base == null) {
                    result(response, "We do not ship to " + country, true);
                } else {
                    double total = base + 1.5 * arguments.path("weightKg").asDouble();
                    result(response, String.format(Locale.ROOT, "Shipping to %s costs %.2f EUR", country, total),
                            false);
                }
            }
            // A protocol error: the tool does not exist at all.
            default -> error(response, -32602, "Unknown tool: " + name);
        }
    }

    private static void result(ObjectNode response, String text, boolean isError) {
        response.set("result", JSON.valueToTree(Map.of(
                "content", List.of(Map.of("type", "text", "text", text)),
                "isError", isError)));
    }

    private static void error(ObjectNode response, int code, String message) {
        response.set("error", JSON.valueToTree(Map.of("code", code, "message", message)));
    }
}
