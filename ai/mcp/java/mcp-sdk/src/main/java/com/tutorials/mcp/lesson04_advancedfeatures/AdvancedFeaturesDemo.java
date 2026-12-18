package com.tutorials.mcp.lesson04_advancedfeatures;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.fakes.FakeSamplingModel;
import com.tutorials.mcp.lesson02_client.CatalogueClient;
import com.tutorials.mcp.support.Await;
import com.tutorials.mcp.support.InMemoryTransport;
import com.tutorials.mcp.support.Quiet;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import io.modelcontextprotocol.spec.McpSchema.LoggingLevel;

/**
 * Lesson 04 entry point: a client that can be called back (sampling, elicitation) and listens for
 * progress and log notifications.
 *
 * @author Animesh Kumar Dubey
 */
public final class AdvancedFeaturesDemo {

    private AdvancedFeaturesDemo() {
    }

    /** A scripted user who confirms every reservation and picks the Riverside branch. */
    public static final Function<ElicitFormRequest, ElicitResult> CONFIRMING_USER = request -> ElicitResult
            .builder(ElicitResult.Action.ACCEPT).content(Map.of("confirm", true, "branch", "Riverside")).build();

    /** A scripted user who says no. */
    public static final Function<ElicitFormRequest, ElicitResult> DECLINING_USER = request -> ElicitResult
            .builder(ElicitResult.Action.DECLINE).build();

    /**
     * Everything a lesson 04 session needs, wired together.
     *
     * @param server        the server
     * @param client        the initialised client
     * @param sampler       the stand-in model answering sampling requests
     * @param notifications progress and log notifications, as readable lines, in arrival order
     * @param elicitations  the questions the server asked the user
     */
    public record Session(McpSyncServer server, McpSyncClient client, FakeSamplingModel sampler,
            List<String> notifications, List<String> elicitations) implements AutoCloseable {

        @Override
        public void close() {
            client.closeGracefully();
            server.closeGracefully();
        }
    }

    /**
     * Connects a fully featured client to the lesson 04 server in-process.
     *
     * @param user how the scripted user answers elicitation requests
     * @return the session
     */
    public static Session open(Function<ElicitFormRequest, ElicitResult> user) {
        InMemoryTransport transport = new InMemoryTransport();
        McpSyncServer server = AdvancedCatalogueServer.build(McpServer.sync(transport.serverProvider()),
                new BookCatalogue());
        FakeSamplingModel sampler = new FakeSamplingModel();
        List<String> notifications = new CopyOnWriteArrayList<>();
        List<String> elicitations = new CopyOnWriteArrayList<>();
        McpSyncClient client = McpClient.sync(transport.clientTransport())
                .requestTimeout(Duration.ofSeconds(5))
                // Registering a handler also advertises the capability in initialize.
                .sampling(sampler)
                .elicitation(request -> {
                    elicitations.add(request.message());
                    return user.apply(request);
                })
                .progressConsumer(p -> notifications.add("progress " + p.progress().intValue() + "/"
                        + p.total().intValue() + " " + p.message()))
                .loggingConsumer(m -> notifications.add("log " + m.level() + " [" + m.logger() + "] " + m.data()))
                .build();
        client.initialize();
        return new Session(server, client, sampler, notifications, elicitations);
    }

    /**
     * Runs the demo.
     *
     * @return output lines
     */
    public static List<String> run() {
        List<String> out = new ArrayList<>();
        try (Session s = open(CONFIRMING_USER)) {
            McpSyncClient client = s.client();
            out.add("client capabilities sent: sampling=" + (client.getClientCapabilities().sampling() != null)
                    + " elicitation=" + (client.getClientCapabilities().elicitation() != null));

            out.add("-- sampling: the server borrows the client's model");
            out.add(CatalogueClient.text(call(client, "write_blurb", Map.of("book_id", "B004"), null)));
            var req = s.sampler().requests().get(0);
            out.add("sampling request seen by host: systemPrompt='" + req.systemPrompt() + "', maxTokens="
                    + req.maxTokens() + ", includeContext=" + req.includeContext());

            out.add("-- elicitation: the server asks the user");
            out.add(CatalogueClient.text(call(client, "reserve_with_confirmation",
                    Map.of("book_id", "B003", "member_id", "M-7"), null)));
            out.add("question shown to the user: " + s.elicitations().get(0));

            out.add("-- progress + logging (client level WARNING... then DEBUG)");
            setLevel(client, LoggingLevel.WARNING);
            out.add(CatalogueClient.text(call(client, "reindex_catalogue", Map.of(), "reindex-1")));
            // 6 progress + 1 WARNING log. They may still be arriving, and not in order (see Await).
            Await.until(() -> s.notifications().size() >= 7, Duration.ofSeconds(5));
            out.addAll(s.notifications().stream().sorted().toList());
            s.notifications().clear();
            setLevel(client, LoggingLevel.DEBUG);
            out.add(CatalogueClient.text(call(client, "reindex_catalogue", Map.of(), null)));
            Await.until(() -> s.notifications().size() >= 8, Duration.ofSeconds(5));
            out.add("with DEBUG and no progress token: "
                    + s.notifications().stream().filter(l -> l.startsWith("log")).count() + " log lines, "
                    + s.notifications().stream().filter(l -> l.startsWith("progress")).count() + " progress");
        }
        try (Session s = open(DECLINING_USER)) {
            out.add("-- a user who declines");
            out.add(CatalogueClient.text(call(s.client(), "reserve_with_confirmation",
                    Map.of("book_id", "B001", "member_id", "M-7"), null)));
        }
        return out;
    }

    /**
     * Calls a tool, optionally with a progress token.
     *
     * @param client        the client
     * @param tool          tool name
     * @param args          arguments
     * @param progressToken token, or {@code null} for no progress
     * @return the result
     */
    static io.modelcontextprotocol.spec.McpSchema.CallToolResult call(McpSyncClient client, String tool,
            Map<String, Object> args, String progressToken) {
        CallToolRequest.Builder b = CallToolRequest.builder(tool).arguments(args);
        if (progressToken != null) {
            b.progressToken(progressToken);
        }
        return client.callTool(b.build());
    }

    /**
     * Prints the demo.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        Quiet.logging();
        System.out.println("Lesson 04: sampling, elicitation, progress and logging");
        run().forEach(System.out::println);
    }

    @SuppressWarnings("deprecation") // logging/setLevel is deprecated from protocol 2026-07-28 (SEP-2577)
    private static void setLevel(McpSyncClient client, LoggingLevel level) {
        client.setLoggingLevel(level);
    }
}
