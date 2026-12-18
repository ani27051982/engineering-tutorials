package com.tutorials.langchain4j.lesson08_agentsmcp;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.transport.stdio.StdioMcpTransport;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolProvider;

/**
 * Lesson 08: an MCP client. {@code langchain4j-mcp} only ships the client side, so the server is
 * {@code mcpserver.TinyMcpServer} from the test sources, started as a child process. The client
 * talks to it over stdin and stdout, and {@link McpToolProvider} turns its tools into tools an AI
 * service can call, exactly like {@code @Tool} methods.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class McpBasics {

    /** Fully qualified name of the demo server in the test sources. */
    public static final String SERVER_CLASS = "mcpserver.TinyMcpServer";

    /** An assistant whose tools come from MCP servers instead of Java methods. */
    public interface Assistant {
        String chat(String message);
    }

    private McpBasics() {
    }

    /**
     * The classpath to start the server with. Under Maven Surefire {@code java.class.path} can be a
     * single manifest jar, so prefer the explicit test classpath when Surefire provides it.
     */
    public static String currentClasspath() {
        String surefire = System.getProperty("surefire.test.class.path");
        return surefire != null && !surefire.isBlank() ? surefire : System.getProperty("java.class.path");
    }

    /** {@code java -cp <classpath> mcpserver.TinyMcpServer}, with the java binary running us. */
    public static List<String> serverCommand(String classpath) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        return List.of(java, "-cp", classpath, SERVER_CLASS);
    }

    /** True when the server class is on the classpath (it lives in target/test-classes). */
    public static boolean serverAvailable() {
        try {
            Class.forName(SERVER_CLASS, false, McpBasics.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * A client over stdio. The protocol version is pinned: without it the client first probes with
     * {@code server/discover} (the newer protocol) and falls back to {@code initialize}, which costs
     * a round trip and depends on how the server rejects the probe.
     */
    public static McpClient client(List<String> command) {
        StdioMcpTransport transport = StdioMcpTransport.builder()
                .command(command)
                .logEvents(false)
                .build();
        return DefaultMcpClient.builder()
                .key("tiny-shop")
                .transport(transport)
                .protocolVersion("2025-11-25")
                .initializationTimeout(Duration.ofSeconds(30))
                .toolExecutionTimeout(Duration.ofSeconds(10))
                .autoHealthCheck(false)
                .build();
    }

    /** All tools of the given clients, optionally narrowed to some names. */
    public static ToolProvider toolProvider(List<McpClient> clients, String... onlyTools) {
        McpToolProvider.Builder builder = McpToolProvider.builder().mcpClients(clients);
        if (onlyTools.length > 0) {
            builder.filterToolNames(onlyTools);
        }
        return builder.build();
    }

    public static Assistant assistant(ChatModel model, ToolProvider tools) {
        return AiServices.builder(Assistant.class)
                .chatModel(model)
                .toolProvider(tools)
                .build();
    }
}
