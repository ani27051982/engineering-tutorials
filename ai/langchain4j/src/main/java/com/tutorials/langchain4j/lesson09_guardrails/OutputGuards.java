package com.tutorials.langchain4j.lesson09_guardrails;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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

    /** Every EUR amount of the knowledge base (kb/catalog and kb/policies). Anything else is invented. */
    static final Set<BigDecimal> KNOWN_PRICES = Stream.of("89.90", "59.00", "49.00", "19.50", "1290", "2490",
            "129", "4.90", "12", "60").map(OutputGuards::amount).collect(Collectors.toUnmodifiableSet());

    public static final String REPROMPT = "Do not mention any price. Point the customer to the product page instead.";

    /** "49.99 EUR", "49,99 €", "€49.99", "EUR 49.99" and "49.99 euros". */
    private static final Pattern PRICE = Pattern.compile("(?:€|\\bEUR)\\s*(?<after>\\d+(?:[.,]\\d+)*)"
            + "|(?<before>\\d+(?:[.,]\\d+)*)\\s*(?:€|EUR\\b|euros?\\b)", Pattern.CASE_INSENSITIVE);

    private OutputGuards() {
    }

    /** One value for "49.90", "49,90" and "49.9": the last separator is decimal before 1 or 2 digits. */
    static BigDecimal amount(String price) {
        int cut = Math.max(price.lastIndexOf('.'), price.lastIndexOf(','));
        boolean decimals = cut >= 0 && price.length() - cut <= 3;
        String whole = (decimals ? price.substring(0, cut) : price).replaceAll("[.,]", "");
        return new BigDecimal(decimals ? whole + "." + price.substring(cut + 1) : whole).stripTrailingZeros();
    }

    /** Reprompts when the answer quotes a price the knowledge base does not have. */
    public static class NoInventedPriceGuard implements OutputGuardrail {
        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            Matcher m = PRICE.matcher(responseFromLLM.text());
            while (m.find()) {
                String price = m.group("after") != null ? m.group("after") : m.group("before");
                if (!KNOWN_PRICES.contains(amount(price))) {
                    return reprompt("Invented price " + price + " EUR", REPROMPT);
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
            return responseFromLLM.text().toLowerCase(Locale.ROOT).contains("bikemart")
                    ? failureWithMessageRemoval("Mentions a competitor")
                    : success();
        }
    }
}
