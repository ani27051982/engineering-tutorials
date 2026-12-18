package com.tutorials.langchain4j.lesson02_aiservices;

import dev.langchain4j.service.Result;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/**
 * Lesson 02: an AI service is just an interface. {@code AiServices} generates a proxy that renders
 * the templates, calls the model and converts the reply to the return type.
 *
 * <p>Author: Animesh Kumar Dubey
 */
// Interface-level system message: used by every method that does not declare its own.
@SystemMessage(fromResource = "/prompts/support-system.txt")
public interface ShopAssistant {

    /**
     * The interface-level system message has a {{shop}} variable, so this method must supply it.
     * The parameter annotated with @UserMessage is the user message itself.
     */
    String answer(@V("shop") String shop, @UserMessage String question);

    /** A user-message template; {@code @V} maps each parameter to a template variable. */
    @SystemMessage("You are a professional translator. Reply with the translation only.")
    @UserMessage("Translate to {{language}}: {{text}}")
    String translate(@V("text") String text, @V("language") String language);

    /** With exactly one parameter the template can call it {{it}}. */
    @SystemMessage("You write terse summaries.")
    @UserMessage("Summarize in at most 5 words: {{it}}")
    String summarize(String text);

    /**
     * No @V here: the variable name comes from the parameter name, which only exists in the
     * bytecode when compiling with {@code -parameters} (see pom.xml). Without it this fails at runtime.
     */
    @SystemMessage("You are a spelling bee judge.")
    @UserMessage("Spell {{word}} backwards")
    String reverse(String word);

    /** {@link Result} wraps the content with token usage, finish reason, sources and tool calls. */
    @SystemMessage("You are the support assistant of Spoke & Chain, a bicycle shop.")
    Result<String> answerWithMetadata(@UserMessage String question);

    /** Streaming variant: needs a StreamingChatModel on the builder; nothing happens until start(). */
    @SystemMessage("You are the support assistant of Spoke & Chain, a bicycle shop.")
    TokenStream stream(@UserMessage String question);
}
