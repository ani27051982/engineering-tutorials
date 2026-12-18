package com.tutorials.langchain4j.lesson09_guardrails;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailResult;

/**
 * Lesson 09: output guardrails run AFTER the model answered. Besides success and failure they can
 * ask for another attempt: {@code retry} resends the same conversation, {@code reprompt} adds a
 * correcting user message first. Attempts are capped by {@code maxRetries}, which counts the first
 * answer too: the default of 2 means one extra attempt.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class OutputGuards {

    /** Prices the shop really has (lesson 06 catalog). Anything else is invented. */
    static final Set<String> KNOWN_PRICES = Set.of("89.90", "59.00", "49.00", "19.50", "1290", "2490", "129", "59");

    public static final String REPROMPT = "Do not mention any price. Point the customer to the product page instead.";

    private static final Pattern PRICE = Pattern.compile("(\\d+(?:\\.\\d{2})?) EUR");

    private OutputGuards() {
    }

    /** Reprompts when the answer quotes a price the catalog does not have. */
    public static class NoInventedPriceGuard implements OutputGuardrail {
        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            Matcher m = PRICE.matcher(responseFromLLM.text());
            while (m.find()) {
                if (!KNOWN_PRICES.contains(m.group(1))) {
                    return reprompt("Invented price " + m.group(1) + " EUR", REPROMPT);
                }
            }
            return success();
        }
    }

    /** Rewrites rude wording instead of failing: the caller gets the cleaned text. */
    public static class ToneGuard implements OutputGuardrail {
        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            String text = responseFromLLM.text();
            String polite = text.replace("stupid question", "good question");
            return polite.equals(text) ? success() : successWith(polite);
        }
    }

    /** Never lets a competitor's name through, and removes the answer from chat memory. */
    public static class CompetitorGuard implements OutputGuardrail {
        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            return responseFromLLM.text().contains("BikeMart")
                    ? failureWithMessageRemoval("Mentions a competitor")
                    : success();
        }
    }
}
