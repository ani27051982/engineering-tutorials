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
     * @param maxRoundTrips loop bound; never write an unbounded tool loop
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
            for (ToolExecutionRequest call : reply.toolExecutionRequests()) {
                // DefaultToolExecutor finds the @Tool method by name and converts the JSON arguments
                String result = new DefaultToolExecutor(tools, call).execute(call, "manual");
                messages.add(ToolExecutionResultMessage.from(call, result));
            }
        }
        throw new IllegalStateException("exceeded " + maxRoundTrips + " tool round trips");
    }
}
