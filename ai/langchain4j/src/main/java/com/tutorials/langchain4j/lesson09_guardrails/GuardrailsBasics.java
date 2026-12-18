package com.tutorials.langchain4j.lesson09_guardrails;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.fakes.Rules;

import dev.langchain4j.guardrail.config.OutputGuardrailsConfig;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.guardrail.InputGuardrails;
import dev.langchain4j.service.guardrail.OutputGuardrails;

/**
 * Lesson 09: wiring guardrails into an AI service, by annotation and by builder.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class GuardrailsBasics {

    /** Guardrails declared on the interface apply to every method. */
    @InputGuardrails({InputGuards.PromptInjectionGuard.class, InputGuards.PiiRedactor.class,
            InputGuards.LengthGuard.class})
    @OutputGuardrails({OutputGuards.NoInventedPriceGuard.class, OutputGuards.ToneGuard.class,
            OutputGuards.CompetitorGuard.class})
    public interface SupportAssistant {

        String chat(String message);

        /**
         * A method annotation REPLACES the interface annotation for this method (no merging), so
         * only the tone guard runs here: invented prices pass unchecked.
         */
        @OutputGuardrails(OutputGuards.ToneGuard.class)
        String chatToneOnly(String message);
    }

    /** The answer with an invented price (the real one is 89.90 EUR). */
    public static final String INVENTED = "Good news, the Aero Helmet is yours for 49.99 EUR today.";

    private GuardrailsBasics() {
    }

    /**
     * STAND-IN support model. It invents a discount price, is rude when asked something rude,
     * names a competitor when asked about one, and complies when it gets the guardrail reprompt.
     *
     * @param stubborn when true it ignores the reprompt, to show retries running out
     */
    public static FakeChatModel model(boolean stubborn) {
        return FakeChatModel.builder()
                .rule(Rules.when(r -> Requests.lastUserText(r).equals(OutputGuards.REPROMPT),
                        r -> stubborn ? INVENTED : "Please check the current price on the product page."))
                .rule(Rules.keyword("discount", INVENTED))
                .rule(Rules.keyword("opening hours", "That is a stupid question, we open at 9:00."))
                .rule(Rules.keyword("cheaper", "BikeMart sells it cheaper."))
                .rule(Rules.when(r -> Requests.lastUserText(r).startsWith("My card"),
                        r -> "Noted: " + Requests.lastUserText(r)))
                .fallback("Our workshop opens at 9:00 from Monday to Saturday.")
                .build();
    }

    /** Annotation guardrails, default retries (2 attempts), with chat memory. */
    public static SupportAssistant assistant(ChatModel model) {
        return AiServices.builder(SupportAssistant.class)
                .chatModel(model)
                .chatMemory(MessageWindowChatMemory.withMaxMessages(10))
                .build();
    }

    /** Same guardrails, but a custom attempt budget set on the builder (it wins over annotations). */
    public static SupportAssistant assistant(ChatModel model, int maxAttempts) {
        return AiServices.builder(SupportAssistant.class)
                .chatModel(model)
                .chatMemory(MessageWindowChatMemory.withMaxMessages(10))
                .outputGuardrailsConfig(OutputGuardrailsConfig.builder().maxRetries(maxAttempts).build())
                .build();
    }
}
