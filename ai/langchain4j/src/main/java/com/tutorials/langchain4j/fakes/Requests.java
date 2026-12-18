package com.tutorials.langchain4j.fakes;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;

/**
 * Small helpers the fake models use to "read" a {@link ChatRequest}, the same way a real LLM reads
 * the whole conversation every time.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class Requests {

    private Requests() {
    }

    /** Text of a message of any kind (tool calls are rendered as {@code name(args)}). */
    public static String text(ChatMessage message) {
        if (message instanceof UserMessage user) {
            return user.contents().stream()
                    .filter(TextContent.class::isInstance)
                    .map(c -> ((TextContent) c).text())
                    .collect(Collectors.joining("\n"));
        }
        if (message instanceof SystemMessage system) {
            return system.text();
        }
        if (message instanceof AiMessage ai) {
            StringBuilder sb = new StringBuilder(ai.text() == null ? "" : ai.text());
            if (ai.hasToolExecutionRequests()) {
                ai.toolExecutionRequests().forEach(t -> sb.append(' ').append(t.name()).append('(').append(t.arguments()).append(')'));
            }
            return sb.toString().trim();
        }
        if (message instanceof ToolExecutionResultMessage tool) {
            return tool.text();
        }
        return String.valueOf(message);
    }

    /** The last message of the conversation (what the model must react to). */
    public static ChatMessage last(ChatRequest request) {
        List<ChatMessage> messages = request.messages();
        return messages.get(messages.size() - 1);
    }

    /** Text of the last user message, or "" when there is none. */
    public static String lastUserText(ChatRequest request) {
        List<ChatMessage> messages = request.messages();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof UserMessage user) {
                return text(user);
            }
        }
        return "";
    }

    /** Lower-cased {@link #lastUserText(ChatRequest)}, handy for keyword rules. */
    public static String lastUserLower(ChatRequest request) {
        return lastUserText(request).toLowerCase(Locale.ROOT);
    }

    /** Text of the first system message, or "" when there is none. */
    public static String systemText(ChatRequest request) {
        return request.messages().stream()
                .filter(SystemMessage.class::isInstance)
                .map(m -> ((SystemMessage) m).text())
                .findFirst()
                .orElse("");
    }

    /** All user messages, oldest first. */
    public static List<String> userTexts(ChatRequest request) {
        return request.messages().stream()
                .filter(UserMessage.class::isInstance)
                .map(Requests::text)
                .toList();
    }

    /** True when the last message is a user message, i.e. a fresh turn with no tool results yet. */
    public static boolean isFreshTurn(ChatRequest request) {
        return last(request) instanceof UserMessage;
    }

    /** Tool results that answer the most recent AI tool-call message (one "round"). */
    public static List<ToolExecutionResultMessage> latestToolResults(ChatRequest request) {
        List<ChatMessage> messages = request.messages();
        List<ToolExecutionResultMessage> results = new ArrayList<>();
        for (int i = messages.size() - 1; i >= 0 && messages.get(i) instanceof ToolExecutionResultMessage r; i--) {
            results.add(0, r);
        }
        return results;
    }

    /** All tool results of the current turn (since the last user message), oldest first. */
    public static List<ToolExecutionResultMessage> turnToolResults(ChatRequest request) {
        List<ChatMessage> messages = request.messages();
        List<ToolExecutionResultMessage> results = new ArrayList<>();
        for (int i = messages.size() - 1; i >= 0 && !(messages.get(i) instanceof UserMessage); i--) {
            if (messages.get(i) instanceof ToolExecutionResultMessage r) {
                results.add(0, r);
            }
        }
        return results;
    }

    /** Names of the tools the caller offered in this request. */
    public static List<String> toolNames(ChatRequest request) {
        List<ToolSpecification> specs = request.toolSpecifications();
        return specs == null ? List.of() : specs.stream().map(ToolSpecification::name).toList();
    }

    /** True when the caller offered a tool with this name. */
    public static boolean offersTool(ChatRequest request, String name) {
        return toolNames(request).contains(name);
    }

    /** Number of AI messages already in the conversation (used to build stable tool-call ids). */
    public static int aiMessageCount(ChatRequest request) {
        return (int) request.messages().stream().filter(AiMessage.class::isInstance).count();
    }

    /** True when the request asks for a JSON-schema response format with this schema name. */
    public static boolean wantsSchema(ChatRequest request, String schemaName) {
        return request.responseFormat() != null
                && request.responseFormat().jsonSchema() != null
                && schemaName.equals(request.responseFormat().jsonSchema().name());
    }
}
