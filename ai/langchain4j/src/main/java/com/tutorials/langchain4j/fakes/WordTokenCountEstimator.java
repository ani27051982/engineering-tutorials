package com.tutorials.langchain4j.fakes;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.TokenCountEstimator;

/**
 * STAND-IN, not a LangChain4j class: counts one token per word plus 3 per message (the per-message
 * framing overhead real chat formats add). Real code would use the provider's estimator, for
 * example {@code OpenAiTokenCountEstimator}, because the window is only as accurate as the count.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class WordTokenCountEstimator implements TokenCountEstimator {

    /** Fixed framing cost per message. */
    public static final int PER_MESSAGE_OVERHEAD = 3;

    @Override
    public int estimateTokenCountInText(String text) {
        return Words.count(text);
    }

    @Override
    public int estimateTokenCountInMessage(ChatMessage message) {
        int tokens = PER_MESSAGE_OVERHEAD + Words.count(Requests.text(message));
        if (message instanceof AiMessage ai && ai.hasToolExecutionRequests()) {
            tokens += ai.toolExecutionRequests().size(); // one token per call id
        }
        return tokens;
    }

    @Override
    public int estimateTokenCountInMessages(Iterable<ChatMessage> messages) {
        int total = 0;
        for (ChatMessage message : messages) {
            total += estimateTokenCountInMessage(message);
        }
        return total;
    }
}
