package com.tutorials.springai1.advisor;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;

/**
 * A request-rewriting advisor: the "Re-Reading" (Re2) technique, which asks the model to read
 * the question twice and is known to improve reasoning answers.
 *
 * <p>{@link BaseAdvisor} is the convenient base for advisors that only change the request
 * ({@link #before}) and/or the response ({@link #after}); it implements both the blocking
 * {@code adviseCall} and the reactive {@code adviseStream} for you. Requests and responses are
 * immutable, so "changing" means building a modified copy with {@code mutate()}.
 *
 * @author Animesh Kumar Dubey
 */
public class ReReadingAdvisor implements BaseAdvisor {

    private final int order;

    /**
     * Creates the advisor.
     *
     * @param order position in the chain; lower values run first on the way in (and last on the way out)
     */
    public ReReadingAdvisor(int order) {
        this.order = order;
    }

    /**
     * Rewrites the user message to "question + Read the question again: question".
     *
     * @param request      the request flowing towards the model
     * @param advisorChain the rest of the chain (not needed here)
     * @return a copy of the request with the augmented user text
     */
    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain advisorChain) {
        String question = request.prompt().getUserMessage().getText();
        String augmented = question + "\nRead the question again: " + question;
        // augmentUserMessage replaces the text of the last user message and keeps everything else.
        return request.mutate()
                .prompt(request.prompt().augmentUserMessage(augmented))
                .build();
    }

    /**
     * Leaves the response untouched.
     *
     * @param response     the response flowing back to the caller
     * @param advisorChain the rest of the chain
     * @return the same response
     */
    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain advisorChain) {
        return response;
    }

    /**
     * Position in the chain.
     *
     * @return the order given at construction
     */
    @Override
    public int getOrder() {
        return order;
    }
}
