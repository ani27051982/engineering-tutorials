package com.tutorials.mcp.fakes;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.tutorials.mcp.lesson06_mcpwithagent.AgentModel;

/**
 * STAND-IN, not a real model: a deterministic, rule-based "LLM" for lesson 06. It reads the
 * conversation like a model would (latest user request, latest tool result) and plans the next step
 * from the tools it was given. Every decision is visible in code, so the agent loop can be tested
 * exactly.
 *
 * <p>Understood requests: {@code find books by <author>} / {@code find <words>}, and
 * {@code reserve "<title>" for M-<n>}.
 *
 * @author Animesh Kumar Dubey
 */
public final class FakeLibrarianModel implements AgentModel {

    private static final Pattern QUOTED = Pattern.compile("\"([^\"]+)\"");

    private static final Pattern MEMBER = Pattern.compile("\\bM-\\d{1,6}\\b");

    private static final Pattern BOOK_LINE = Pattern.compile("^(B\\d{3}) \\| ([^|]+) \\|.*\\| (available|on loan)$");

    private int ids;

    @Override
    public Turn next(List<Message> conversation, List<ToolSpec> tools) {
        String request = lastOf(conversation, Role.USER).content();
        String lower = request.toLowerCase(Locale.ROOT);
        Message last = conversation.get(conversation.size() - 1);

        if (last.role() == Role.TOOL) {
            return afterTool(request, last, tools);
        }
        if (lower.startsWith("reserve") || lower.contains(" reserve ")) {
            Matcher title = QUOTED.matcher(request);
            if (!title.find()) {
                return new FinalAnswer("Which book? Please put the title in quotes.");
            }
            return call(tools, "search_books", Map.of("query", title.group(1), "limit", 1));
        }
        if (lower.startsWith("find")) {
            String query = lower.replaceFirst("^find (books )?(by |about )?", "").trim();
            return call(tools, "search_books", Map.of("query", query, "limit", 5));
        }
        return new FinalAnswer("I can search the catalogue and reserve books.");
    }

    private Turn afterTool(String request, Message result, List<ToolSpec> tools) {
        if (result.content().startsWith("ERROR:")) {
            return new FinalAnswer("That did not work: " + result.content().substring(6).trim());
        }
        if ("reserve_book".equals(result.toolName())) {
            return new FinalAnswer("Done. " + result.content());
        }
        List<String[]> books = new ArrayList<>();
        for (String line : result.content().split("\n")) {
            Matcher m = BOOK_LINE.matcher(line.trim());
            if (m.matches()) {
                books.add(new String[] { m.group(1), m.group(2).trim(), m.group(3) });
            }
        }
        if (books.isEmpty()) {
            return new FinalAnswer("I found no matching books.");
        }
        if (!request.toLowerCase(Locale.ROOT).contains("reserve")) {
            return new FinalAnswer("I found: " + String.join(", ", books.stream().map(b -> b[1] + " (" + b[2] + ")")
                    .toList()) + ".");
        }
        String[] book = books.get(0);
        if (!"available".equals(book[2])) {
            return new FinalAnswer(book[1] + " is on loan right now, so I did not reserve it.");
        }
        Matcher member = MEMBER.matcher(request);
        if (!member.find()) {
            return new FinalAnswer("Which member id should I reserve " + book[1] + " for?");
        }
        return call(tools, "reserve_book", Map.of("book_id", book[0], "member_id", member.group()));
    }

    private Turn call(List<ToolSpec> tools, String name, Map<String, Object> args) {
        // A model can only call what it was given: with no such tool, it has to say so.
        if (tools.stream().noneMatch(t -> t.name().equals(name))) {
            return new FinalAnswer("I do not have a tool for that (" + name + ").");
        }
        return new ToolCall("call-" + (++ids), name, args);
    }

    private static Message lastOf(List<Message> conversation, Role role) {
        for (int i = conversation.size() - 1; i >= 0; i--) {
            if (conversation.get(i).role() == role) {
                return conversation.get(i);
            }
        }
        throw new IllegalStateException("no " + role + " message");
    }
}
