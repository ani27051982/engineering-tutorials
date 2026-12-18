package com.tutorials.mcp.lesson03_transports;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.tutorials.mcp.lesson02_client.CatalogueClient;
import com.tutorials.mcp.support.Json;
import com.tutorials.mcp.support.Quiet;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.StdioClientTransport;

/**
 * Lesson 03 entry point (stdio): launch {@link StdioCatalogueServer} in a child JVM and use it.
 *
 * @author Animesh Kumar Dubey
 */
public final class StdioTransportDemo {

    private StdioTransportDemo() {
    }

    /**
     * Opens a client on a freshly started child process.
     *
     * @param stderr collects the child's stderr lines (the SDK forwards them to this handler)
     * @return an initialised client; closing it terminates the child
     */
    public static McpSyncClient connect(List<String> stderr) {
        StdioClientTransport transport = new StdioClientTransport(
                ChildJvm.forMainClass(StdioCatalogueServer.class), Json.mapper());
        transport.setStdErrorHandler(stderr::add);
        McpSyncClient client = McpClient.sync(transport)
                // A cold JVM needs a moment; the initialize timeout covers process start-up too.
                .initializationTimeout(Duration.ofSeconds(30))
                .requestTimeout(Duration.ofSeconds(10))
                .build();
        client.initialize();
        return client;
    }

    /**
     * Runs the demo and returns its output.
     *
     * @return output lines
     */
    public static List<String> run() {
        List<String> out = new ArrayList<>();
        List<String> stderr = new CopyOnWriteArrayList<>();
        McpSyncClient client = connect(stderr);
        try {
            out.add("connected to " + client.getServerInfo().name() + " over stdio (child JVM)");
            out.add("tools: " + CatalogueClient.allTools(client).stream().map(t -> t.name()).toList());
            new CatalogueClient(client).searchBooks("gibson", 3).forEach(b -> out.add("found " + b.title()));
        } finally {
            client.closeGracefully(); // completes the streams, then destroys the process
        }
        out.add("child stderr said: " + firstBanner(stderr));
        return out;
    }

    /**
     * The child's start-up line. stderr is read on its own thread, so wait (bounded) for it.
     *
     * @param stderr lines collected so far
     * @return the banner line, or a placeholder after 5 seconds
     */
    static String firstBanner(List<String> stderr) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            for (String line : stderr) {
                if (line.startsWith("library-catalogue")) {
                    return line;
                }
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return "(no banner)";
    }

    /**
     * Prints the demo.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        Quiet.logging();
        System.out.println("Lesson 03a: stdio transport, server in a child JVM");
        run().forEach(System.out::println);
    }
}
