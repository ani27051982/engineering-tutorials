package com.tutorials.langchain4j.lesson08_agentsmcp;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/**
 * Lesson 08: the AI agents used by the workflows. An agent is an AI service method with an
 * {@code @Agent} annotation. The description is what a supervisor reads to pick an agent, and the
 * output key is the name under which the result lands in the shared {@code AgenticScope}.
 * Arguments are read from the scope by their {@code @V} names, so names are the wiring. The agent
 * name defaults to the METHOD name ("write"), which is what a supervisor plans with, so name agents.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class ShopAgents {

    private ShopAgents() {
    }

    /** Step 2 of the sequence: reads "product" and "price" from the scope, writes "blurb". */
    public interface BlurbWriter {
        @SystemMessage("You write product blurbs for Spoke & Chain, a bicycle shop.")
        @UserMessage("Write a one sentence blurb for {{product}} that costs {{price}}.")
        @Agent(name = "blurbWriter", description = "Writes a one sentence product blurb", outputKey = "blurb")
        String write(@V("product") String product, @V("price") String price);
    }

    /** Step 3 of the sequence: reads "blurb", writes "finalBlurb". */
    public interface BlurbEditor {
        @UserMessage("Shorten this blurb to at most 8 words and end it with an exclamation mark: {{blurb}}")
        @Agent(name = "blurbEditor", description = "Shortens a product blurb", outputKey = "finalBlurb")
        String edit(@V("blurb") String blurb);
    }

    /** Used by the supervisor: turns collected facts into a customer reply. */
    public interface ReplyWriter {
        @UserMessage("Write a short friendly reply to a customer using only these facts: {{facts}}")
        @Agent(name = "replyWriter",
                description = "Writes a short, friendly reply to the customer from the given facts",
                outputKey = "reply")
        String write(@V("facts") String facts);
    }
}
