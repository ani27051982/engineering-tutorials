package com.tutorials.springai1.advisor;

import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.SafeGuardAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.stereotype.Service;

/**
 * Advisors: Spring AI's interceptor chain around every model call (think servlet filters for LLMs).
 *
 * <p>An advisor can rewrite the request (add context, memory, instructions), inspect or rewrite
 * the response, short-circuit the call, or measure it. Advisors are ordered by
 * {@code getOrder()}: lower runs first on the way to the model and last on the way back. This class
 * combines built-in advisors ({@link SimpleLoggerAdvisor}, {@link SafeGuardAdvisor}) with the two
 * custom ones in this package.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class AdvisorDemos {

    /** Reply SafeGuardAdvisor returns instead of calling the model. */
    public static final String BLOCKED = "Sorry, I can't help with that request.";

    private final ChatClient guarded;

    private final ChatClient reReading;

    private final ChatClient tracked;

    private final UsageTrackingAdvisor usageTracker = new UsageTrackingAdvisor();

    /**
     * Builds three clients with different advisor chains.
     *
     * @param builder auto-configured ChatClient builder
     */
    public AdvisorDemos(ChatClient.Builder builder) {
        // SafeGuardAdvisor blocks requests containing sensitive words before they reach the model,
        // which saves money and keeps forbidden content away from the provider. In 1.x it compares
        // case-sensitively, so list the spellings people type; "PassWord" still gets through
        // (Spring AI 2.x ignores case). A word list is a first filter, not a security boundary.
        this.guarded = builder.clone()
                .defaultAdvisors(SafeGuardAdvisor.builder()
                        .sensitiveWords(List.of("password", "Password", "PASSWORD",
                                "credit card", "Credit card", "Credit Card", "CREDIT CARD"))
                        .failureResponse(BLOCKED)
                        .order(0)
                        .build())
                // SimpleLoggerAdvisor logs request and response at DEBUG level
                // (logging.level.org.springframework.ai.chat.client.advisor=DEBUG to see them).
                .defaultAdvisors(new SimpleLoggerAdvisor())
                .build();
        this.reReading = builder.clone().defaultAdvisors(new ReReadingAdvisor(0)).build();
        this.tracked = builder.clone().defaultAdvisors(usageTracker).build();
    }

    /**
     * Sends a question through the safeguard; sensitive questions never reach the model.
     *
     * @param question user text
     * @return the answer, or {@link #BLOCKED}
     */
    public String askGuarded(String question) {
        return guarded.prompt().user(question).call().content();
    }

    /**
     * Sends a question through the Re2 advisor; the fake model echoes what it received, so the
     * rewritten prompt is visible in the answer.
     *
     * @param question user text
     * @return the answer
     */
    public String askReReading(String question) {
        return reReading.prompt().user(question).call().content();
    }

    /**
     * Sends a question billed to a tenant and returns the tenant's running token total.
     *
     * @param tenant   who to bill
     * @param question user text
     * @return total tokens used by this tenant so far, read from the response context
     */
    public long askTracked(String tenant, String question) {
        ChatClientResponse response = tracked.prompt()
                .user(question)
                // Advisor parameters are how callers configure an advisor per request.
                .advisors(a -> a.param(UsageTrackingAdvisor.TENANT, tenant))
                .call()
                .chatClientResponse();
        return (long) response.context().get(UsageTrackingAdvisor.TOTAL_TOKENS);
    }

    /**
     * The tracker, so callers can read totals without a call.
     *
     * @return the usage tracking advisor instance used by this service
     */
    public UsageTrackingAdvisor usageTracker() {
        return usageTracker;
    }
}
