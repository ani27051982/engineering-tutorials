package com.tutorials.langchain4j.lesson07_advancedrag;

import java.util.List;

import com.tutorials.langchain4j.fakes.FakeChatModel;

/**
 * Lesson 07 entry point: the same questions through the naive and the advanced pipeline.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class AdvancedRagDemo {

    private AdvancedRagDemo() {
    }

    public static void main(String[] args) {
        System.out.println("== 07-advanced-rag ==");
        AdvancedRag.Stores stores = AdvancedRag.inMemory();

        List<String> naiveLog = AdvancedRag.newLog();
        AdvancedRag.ShopQa naive = AdvancedRag.qa(AdvancedRagModel.model(), AdvancedRag.naive(stores, naiveLog));
        List<String> log = AdvancedRag.newLog();
        AdvancedRag.ShopQa advanced = AdvancedRag.qa(AdvancedRagModel.model(), AdvancedRag.augmentor(
                AdvancedRagModel.model(), stores, new AdvancedRag.Options(true, true, true), log));

        String[] conversation = {
                "How much time until my package shows up?",
                "Tell me about the full service.",
                "And how much does it cost?",
                "How much does the Aero Helmet cost?"
        };
        for (String question : conversation) {
            naiveLog.clear();
            log.clear();
            System.out.println("Q: " + question);
            System.out.println("  naive:    " + naive.ask(question).content());
            System.out.println("  advanced: " + advanced.ask(question).content());
            // Retrievals run in parallel, so the log order varies: sort it for a stable printout.
            log.stream().sorted().forEach(l -> System.out.println("     " + l));
        }
    }
}
