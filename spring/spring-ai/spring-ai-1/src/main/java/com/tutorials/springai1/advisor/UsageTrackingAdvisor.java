package com.tutorials.springai1.advisor;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

/**
 * An around advisor that measures: it counts tokens per "tenant" (any key the caller passes as an
 * advisor parameter) and adds the running total to the response context.
 *
 * <p>{@link CallAdvisor} is the low-level interface: {@link #adviseCall} receives the request and
 * the chain, and decides when (and whether) to call {@code chain.nextCall(...)}. That makes it
 * possible to short-circuit (like {@code SafeGuardAdvisor}), retry, or, as here, look at the
 * response after the model answered. Advisor parameters ({@code .advisors(a -> a.param(k, v))})
 * travel in the request context, a map shared by all advisors of one call.
 *
 * @author Animesh Kumar Dubey
 */
public class UsageTrackingAdvisor implements CallAdvisor {

    /** Advisor parameter naming who to bill; requests without it are billed to "anonymous". */
    public static final String TENANT = "usage_tenant";

    /** Context key under which the running total for the tenant is returned. */
    public static final String TOTAL_TOKENS = "usage_total_tokens";

    private final Map<String, Long> totals = new ConcurrentHashMap<>();

    /**
     * Calls the rest of the chain, then records the usage reported by the model.
     *
     * @param request the request
     * @param chain   the remaining advisors and finally the model
     * @return the response, with the tenant's running total in its context
     */
    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        String tenant = String.valueOf(request.context().getOrDefault(TENANT, "anonymous"));

        ChatClientResponse response = chain.nextCall(request); // <- the model is called in here

        ChatResponse chatResponse = response.chatResponse();
        Usage usage = chatResponse == null ? null : chatResponse.getMetadata().getUsage();
        int tokens = usage == null || usage.getTotalTokens() == null ? 0 : usage.getTotalTokens();
        // long: a busy tenant can pass the 2.1 billion tokens an int holds.
        long total = totals.merge(tenant, (long) tokens, Long::sum);
        // The response is immutable too: add to the context through a mutated copy.
        return response.mutate().context(TOTAL_TOKENS, total).build();
    }

    /**
     * Running total for one tenant.
     *
     * @param tenant tenant key
     * @return tokens used so far, 0 if unknown
     */
    public long totalFor(String tenant) {
        return totals.getOrDefault(tenant, 0L);
    }

    /**
     * Name shown in logs and observations.
     *
     * @return the simple class name
     */
    @Override
    public String getName() {
        return getClass().getSimpleName();
    }

    /**
     * Runs late (high number = close to the model), so it sees the final response of the model.
     *
     * @return the order value
     */
    @Override
    public int getOrder() {
        return 1000;
    }
}
