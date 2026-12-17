package com.tutorials.springai1.fake;

import java.util.Optional;

import org.springframework.ai.chat.messages.AssistantMessage;

/**
 * One deterministic "skill" of the fake chat model: given a request, either answer or pass.
 *
 * <p>The {@link FakeChatModel} asks its rules in order and uses the first answer. Rules can
 * return plain text, JSON (structured output) or an {@link AssistantMessage} with tool calls,
 * exactly the three kinds of output a real LLM produces.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface ReplyRule {

    /**
     * Tries to answer the request.
     *
     * @param request the prompt and available tools
     * @return the assistant message, or empty to let the next rule try
     */
    Optional<AssistantMessage> reply(FakeRequest request);

    /**
     * Convenience for rules that answer with plain text.
     *
     * @param text the reply text
     * @return an assistant message holding the text
     */
    static Optional<AssistantMessage> text(String text) {
        return Optional.of(new AssistantMessage(text));
    }
}
