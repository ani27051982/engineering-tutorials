package com.tutorials.langchain4j.lesson04_tools;

import java.util.ArrayList;
import java.util.List;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.service.tool.DefaultToolExecutor;

/**
 * Lesson 04: the tool loop written by hand with the low-level API. This is what AiServices does
 * for you; write it yourself only when you need full control (custom approval, auditing, budgets).
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class ManualToolLoop {

    private ManualToolLoop() {
    }

    /**
     * @param maxRoundTrips how many model calls at most; never write an unbounded tool loop
     * @return the final answer and the transcript (for inspection)
     */
    public static List<ChatMessage> run(ChatModel model, Object tools, String question, int maxRoundTrips) {
        List<ToolSpecification> specs = ToolSpecifications.toolSpecificationsFrom(tools);
        List<ChatMessage> messages = new ArrayList<>(List.of(UserMessage.from(question)));
        for (int round = 0; round < maxRoundTrips; round++) {
            AiMessage reply = model.chat(ChatRequest.builder().messages(messages).toolSpecifications(specs).build()).aiMessage();
            messages.add(reply);
            if (!reply.hasToolExecutionRequests()) {
                return messages;
            }
            if (round == maxRoundTrips - 1) {
                break; // no model call is left to read the results, so do not cause their side effects
            }
            for (ToolExecutionRequest call : reply.toolExecutionRequests()) {
                messages.add(ToolExecutionResultMessage.from(call, execute(tools, specs, call)));
            }
        }
        throw new IllegalStateException("exceeded " + maxRoundTrips + " tool round trips");
    }

    /** Runs one call. An invented name or unusable arguments become text the model can react to. */
    private static String execute(Object tools, List<ToolSpecification> specs, ToolExecutionRequest call) {
        if (specs.stream().noneMatch(spec -> spec.name().equals(call.name()))) {
            return "There is no tool called " + call.name() + ".";
        }
        try {
            // DefaultToolExecutor finds the @Tool method by name and converts the JSON arguments. When
            // the tool itself throws, it returns the exception's message: see the guide's first gotcha.
            return new DefaultToolExecutor(tools, call).execute(call, "manual");
        } catch (RuntimeException e) {
            return "Invalid arguments for " + call.name() + ", send valid JSON.";
        }
    }
}
