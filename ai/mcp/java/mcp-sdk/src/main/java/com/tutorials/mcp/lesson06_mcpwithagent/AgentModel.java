package com.tutorials.mcp.lesson06_mcpwithagent;

import java.util.List;
import java.util.Map;

/**
 * Lesson 06: the smallest possible "LLM with tool calling" contract, provider-neutral.
 *
 * <p>Every chat API with function calling (Anthropic Messages, OpenAI, Gemini, Spring AI's
 * {@code ChatModel}, LangChain4j's {@code ChatModel}) boils down to this: given the conversation and
 * the tool definitions, return either a tool call or a final answer. Keeping the agent loop on this
 * interface makes it testable with a deterministic stand-in and portable across providers.
 *
 * @author Animesh Kumar Dubey
 */
public interface AgentModel {

    /**
     * Decides the next step.
     *
     * @param conversation everything so far, oldest first
     * @param tools        the tools the model may call
     * @return a tool call or a final answer
     */
    Turn next(List<Message> conversation, List<ToolSpec> tools);

    /** What the model wants to do next. */
    sealed interface Turn permits ToolCall, FinalAnswer {
    }

    /**
     * The model asks the host to run a tool.
     *
     * @param id        correlation id, echoed in the tool result message
     * @param name      tool name
     * @param arguments JSON arguments
     */
    record ToolCall(String id, String name, Map<String, Object> arguments) implements Turn {
    }

    /**
     * The model is done.
     *
     * @param text the answer for the user
     */
    record FinalAnswer(String text) implements Turn {
    }

    /** Conversation roles. */
    enum Role {
        /** Instructions from the host application. */
        SYSTEM,
        /** The human. */
        USER,
        /** The model (including its tool calls). */
        ASSISTANT,
        /** A tool result fed back to the model. */
        TOOL
    }

    /**
     * One conversation entry.
     *
     * @param role     who said it
     * @param content  text (for a tool call: a rendering of the call)
     * @param toolName for tool calls and tool results, the tool's name; otherwise {@code null}
     */
    record Message(Role role, String content, String toolName) {

        /**
         * A message without a tool.
         *
         * @param role    who said it
         * @param content text
         * @return the message
         */
        public static Message of(Role role, String content) {
            return new Message(role, content, null);
        }
    }

    /**
     * A tool as the model sees it: a function schema.
     *
     * @param name        tool name
     * @param description what it does (goes into the model's context!)
     * @param parameters  JSON Schema of the arguments
     * @param readOnly    whether the server says it has no side effects (a hint)
     */
    record ToolSpec(String name, String description, Map<String, Object> parameters, boolean readOnly) {
    }
}
