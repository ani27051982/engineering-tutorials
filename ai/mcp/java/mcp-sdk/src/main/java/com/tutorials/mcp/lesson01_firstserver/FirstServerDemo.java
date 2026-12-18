package com.tutorials.mcp.lesson01_firstserver;

import java.util.List;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.support.Json;
import com.tutorials.mcp.support.Quiet;

/**
 * Lesson 01 entry point: drive the catalogue server with raw JSON-RPC and print the conversation.
 *
 * <p>Run: {@code make run LESSON=lesson01_firstserver.FirstServerDemo} (or {@code make run-all}).
 *
 * @author Animesh Kumar Dubey
 */
public final class FirstServerDemo {

    /** The scripted conversation: what a host sends, in order. {@code null} marks a notification. */
    public static final List<String> SCRIPT = List.of(
            """
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",\
            "capabilities":{},"clientInfo":{"name":"raw-client","version":"0.0.1"}}}""",
            """
            {"jsonrpc":"2.0","method":"notifications/initialized"}""",
            """
            {"jsonrpc":"2.0","id":2,"method":"tools/list"}""",
            """
            {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"search_books",\
            "arguments":{"query":"dune"}}}""",
            """
            {"jsonrpc":"2.0","id":4,"method":"resources/read","params":{"uri":"catalogue://books/B003"}}""",
            """
            {"jsonrpc":"2.0","id":5,"method":"prompts/get","params":{"name":"summarise_book",\
            "arguments":{"book_id":"B001","audience":"children"}}}""",
            """
            {"jsonrpc":"2.0","id":6,"method":"resources/read","params":{"uri":"catalogue://books/B999"}}""");

    private FirstServerDemo() {
    }

    /**
     * Runs {@link #SCRIPT} against a fresh server and returns each exchange.
     *
     * @return lines of the form {@code >>> request} and {@code <<< response} (canonical JSON)
     */
    public static List<String> transcript() {
        var out = new java.util.ArrayList<String>();
        try (RawJsonRpcSession session = new RawJsonRpcSession(new BookCatalogue())) {
            for (String line : SCRIPT) {
                out.add(">>> " + line);
                if (line.contains("\"id\"")) {
                    out.add("<<< " + Json.prettyJson(session.request(line)));
                } else {
                    session.notify(line);
                    out.add("<<< (notification: no response)");
                }
            }
        }
        return out;
    }

    /**
     * Prints the transcript.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        Quiet.logging();
        System.out.println("Lesson 01: an MCP server is a JSON-RPC 2.0 peer (stdio framing, in-process pipes)");
        transcript().forEach(System.out::println);
    }
}
