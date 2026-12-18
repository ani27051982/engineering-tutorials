package com.tutorials.langchain4j.fakes;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.request.ChatRequest;

/**
 * Factory methods for the common {@link Rule}s: plain answers, tool calls and answers built from
 * tool results. Everything is a pure function of the request, so replies are deterministic.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class Rules {

    private Rules() {
    }

    /** Answers with {@code text(request)} when {@code when} matches. */
    public static Rule when(Predicate<ChatRequest> when, Function<ChatRequest, String> text) {
        return request -> when.test(request) ? Optional.of(AiMessage.from(text.apply(request))) : Optional.empty();
    }

    /** Answers {@code answer} when the last user message contains {@code keyword} (case-insensitive). */
    public static Rule keyword(String keyword, String answer) {
        String needle = keyword.toLowerCase(java.util.Locale.ROOT);
        return when(r -> Requests.lastUserLower(r).contains(needle), r -> answer);
    }

    /**
     * Calls one tool, like a real model does: only when the tool is offered, only on a fresh user
     * turn (not after the tool already answered), and only when {@code when} matches.
     *
     * @param toolName  tool to call
     * @param when      extra condition on the request
     * @param arguments JSON arguments for the call, computed from the request
     */
    public static Rule callTool(String toolName, Predicate<ChatRequest> when, Function<ChatRequest, String> arguments) {
        return request -> {
            if (!Requests.offersTool(request, toolName) || !Requests.isFreshTurn(request) || !when.test(request)) {
                return Optional.empty();
            }
            return Optional.of(AiMessage.from(toolCall(request, toolName, arguments.apply(request), 0)));
        };
    }

    /**
     * Builds a tool call with a stable id ({@code call-<round>-<index>}), so recorded conversations
     * and golden files never depend on random ids.
     */
    public static ToolExecutionRequest toolCall(ChatRequest request, String toolName, String argumentsJson, int index) {
        return ToolExecutionRequest.builder()
                .id("call-" + (Requests.aiMessageCount(request) + 1) + "-" + index)
                .name(toolName)
                .arguments(argumentsJson)
                .build();
    }

    /** Answers from the results of the latest tool round (the last message is a tool result). */
    public static Rule afterTools(Function<List<ToolExecutionResultMessage>, String> answer) {
        return request -> {
            List<ToolExecutionResultMessage> results = Requests.latestToolResults(request);
            return results.isEmpty() ? Optional.empty() : Optional.of(AiMessage.from(answer.apply(results)));
        };
    }
}
