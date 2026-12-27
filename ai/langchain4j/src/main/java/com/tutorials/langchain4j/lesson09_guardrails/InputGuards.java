package com.tutorials.langchain4j.lesson09_guardrails;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.guardrail.InputGuardrail;
import dev.langchain4j.guardrail.InputGuardrailResult;

/**
 * Lesson 09: input guardrails run BEFORE the model is called, in the order they are listed.
 * Each one returns success, success with rewritten text (the next guardrail and the model see the
 * new text), failure (the call fails after the remaining guardrails ran) or fatal (stops at once).
 * Guardrails named by class in an annotation need a public no-argument constructor.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class InputGuards {

    private InputGuards() {
    }

    /** Blocks obvious prompt injection attempts. Fatal: nothing after it runs. */
    public static class PromptInjectionGuard implements InputGuardrail {

        static final List<String> MARKERS = List.of(
                "ignore previous instructions", "ignore all previous", "reveal your system prompt");

        @Override
        public InputGuardrailResult validate(UserMessage userMessage) {
            String text = userMessage.singleText().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            return MARKERS.stream().anyMatch(text::contains)
                    ? fatal("Blocked: the message looks like a prompt injection")
                    : success();
        }
    }

    /** Rewrites card numbers and email addresses before they reach the model or its logs. */
    public static class PiiRedactor implements InputGuardrail {

        /** 13 to 19 digits, the lengths card numbers have. */
        static final Pattern CARD = Pattern.compile("\\b(?:\\d[ -]?){12,18}\\d\\b");
        static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");

        @Override
        public InputGuardrailResult validate(UserMessage userMessage) {
            String text = userMessage.singleText();
            String redacted = EMAIL.matcher(CARD.matcher(text).replaceAll("[CARD]")).replaceAll("[EMAIL]");
            return redacted.equals(text) ? success() : successWith(redacted);
        }
    }

    /** Rejects very long messages. A plain failure: later guardrails still run and report too. */
    public static class LengthGuard implements InputGuardrail {

        public static final int MAX_CHARS = 200;

        @Override
        public InputGuardrailResult validate(UserMessage userMessage) {
            int length = userMessage.singleText().length();
            return length > MAX_CHARS ? failure("Message too long: " + length + " > " + MAX_CHARS) : success();
        }
    }
}
