package com.tutorials.langchain4j.fakes;

import java.util.Optional;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.request.ChatRequest;

/**
 * One behaviour of the fake model: look at the whole request and either answer or pass.
 * The fake asks its rules in order and the first answer wins, so put specific rules first.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@FunctionalInterface
public interface Rule {

    /**
     * @param request the full request, exactly as a real provider would receive it
     * @return the reply, or empty to let the next rule decide
     */
    Optional<AiMessage> reply(ChatRequest request);
}
