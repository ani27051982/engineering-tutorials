package com.tutorials.springmcp.fake;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.definition.ToolDefinition;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * STAND-IN for a real LLM: a deterministic, offline {@link ChatModel} that "decides" which MCP tool
 * to call with keyword rules, so every demo and test gives the same output with no API key.
 *
 * <p>It follows the Spring AI 2.x contract (see {@code spring/spring-ai/spring-ai-2}'s fake package):
 * one call is one generation. When it wants a tool it answers with tool calls and finish reason
 * {@code TOOL_CALLS}; ChatClient's auto-registered {@code ToolCallingAdvisor} runs the tool (here an
 * MCP tool, through {@code SyncMcpToolCallback}) and calls the model again with the result.
 *
 * <p>Like a real model it only knows what is in the prompt: the user's words, the tool definitions
 * (names and JSON schemas that came from the MCP server's {@code tools/list}) and tool results.
 *
 * @author Animesh Kumar Dubey
 */
public class FakeLibrarianChatModel implements ChatModel {

    /** Model name reported in metadata. */
    public static final String MODEL_NAME = "fake-librarian-1";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern FIND = Pattern.compile("(?i)^(?:find|search for|look for)\\s+(?:books?\\s+(?:by|about)\\s+)?(.+?)[.?!]?$");
    private static final Pattern RESERVE = Pattern.compile("(?i)reserve\\s+\"([^\"]+)\"\\s+for\\s+(M-\\d+)");
    private static final Pattern LINE = Pattern.compile("^(B\\d{3}) \\| ([^|]+) \\| [^|]+ \\| \\d+ \\| (available|on loan)$");

    private final ToolCallingManager toolCallingManager;
    private final ToolCallingChatOptions options = ToolCallingChatOptions.builder().model(MODEL_NAME)
            .temperature(0.0).build();
    private final List<String> toolCalls = new CopyOnWriteArrayList<>();

    /**
     * Creates the model.
     *
     * @param toolCallingManager turns the tool callbacks in the options into tool definitions
     */
    public FakeLibrarianChatModel(ToolCallingManager toolCallingManager) {
        this.toolCallingManager = toolCallingManager;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        ChatOptions effective = prompt.getOptions() != null ? prompt.getOptions() : options;
        List<ToolDefinition> tools = effective instanceof ToolCallingChatOptions tco
                ? toolCallingManager.resolveToolDefinitions(tco) : List.of();
        AssistantMessage answer = decide(prompt.getInstructions(), tools);
        String finish = answer.hasToolCalls() ? "TOOL_CALLS" : "STOP";
        return new ChatResponse(List.of(new Generation(answer, ChatGenerationMetadata.builder().finishReason(finish)
                .build())), ChatResponseMetadata.builder().model(MODEL_NAME).build());
    }

    @Override
    public ChatOptions getOptions() {
        return options;
    }

    /**
     * Every tool call this model asked for, as {@code name {args}}, oldest first.
     *
     * @return the calls
     */
    public List<String> toolCalls() {
        return List.copyOf(toolCalls);
    }

    private AssistantMessage decide(List<Message> messages, List<ToolDefinition> tools) {
        String user = lastUserText(messages);
        Matcher reserve = RESERVE.matcher(user);
        Message last = messages.get(messages.size() - 1);

        if (last instanceof ToolResponseMessage response) {
            ToolResponseMessage.ToolResponse result = response.getResponses().get(0);
            String text = toolText(result.responseData());
            if (result.name().equals("search_books") && reserve.find()) {
                return reserveFromSearch(text, reserve.group(1), reserve.group(2), tools);
            }
            if (result.name().equals("reserve_book")) {
                return answer(text.startsWith("Reserved") ? "Done. " + text : "That did not work: " + text);
            }
            return answer("Here is what the catalogue says: " + text.replace("\n", "; "));
        }
        if (reserve.find()) {
            return callTool(tools, "search_books", Map.of("query", reserve.group(1), "limit", 1));
        }
        Matcher find = FIND.matcher(user.strip());
        if (find.matches()) {
            return callTool(tools, "search_books", Map.of("query", find.group(1)));
        }
        return answer("I can search the catalogue and reserve books. Try \"Find books by Gibson\".");
    }

    private AssistantMessage reserveFromSearch(String searchText, String title, String member,
            List<ToolDefinition> tools) {
        for (String line : searchText.split("\n")) {
            Matcher m = LINE.matcher(line);
            if (m.matches() && m.group(2).equalsIgnoreCase(title)) {
                if (m.group(3).equals("on loan")) {
                    return answer(m.group(2) + " is on loan right now, so I did not reserve it.");
                }
                Map<String, Object> args = new LinkedHashMap<>();
                args.put("book_id", m.group(1));
                args.put("member_id", member);
                return callTool(tools, "reserve_book", args);
            }
        }
        return answer("I could not find \"" + title + "\" in the catalogue.");
    }

    private AssistantMessage callTool(List<ToolDefinition> tools, String name, Map<String, Object> args) {
        // A model can only call what it was offered: the MCP server's tools/list decides.
        if (tools.stream().noneMatch(t -> t.name().equals(name))) {
            return answer("I do not have a tool for that.");
        }
        String json = JSON.writeValueAsString(new TreeMap<>(args)); // sorted: reproducible traces
        toolCalls.add(name + " " + json);
        AssistantMessage.ToolCall call = new AssistantMessage.ToolCall("call-" + toolCalls.size(), "function", name,
                json);
        return AssistantMessage.builder().content("").toolCalls(List.of(call)).build();
    }

    private static AssistantMessage answer(String text) {
        return new AssistantMessage(text);
    }

    private static String lastUserText(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getMessageType() == MessageType.USER) {
                return Optional.ofNullable(messages.get(i).getText()).orElse("");
            }
        }
        return "";
    }

    /**
     * What Spring AI's MCP tool callback hands back is the JSON of the MCP {@code content} array,
     * for example {@code [{"text":"..."}]}. A real model reads that JSON as is; the
     * stand-in extracts the text blocks. Anything else (an error message) is returned unchanged.
     */
    static String toolText(String responseData) {
        try {
            JsonNode node = JSON.readTree(responseData);
            if (node.isArray()) {
                List<String> texts = new ArrayList<>();
                node.forEach(block -> {
                    if (block.has("text")) {
                        texts.add(block.get("text").asString());
                    }
                });
                return String.join("\n", texts);
            }
            return node.isString() ? node.asString() : responseData;
        } catch (RuntimeException e) {
            return responseData;
        }
    }
}
