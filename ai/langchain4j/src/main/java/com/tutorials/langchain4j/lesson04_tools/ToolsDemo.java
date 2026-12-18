package com.tutorials.langchain4j.lesson04_tools;

import java.util.List;

import com.tutorials.langchain4j.fakes.FakeChatModel;

import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.service.Result;

/**
 * Lesson 04 entry point.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class ToolsDemo {

    private ToolsDemo() {
    }

    public static void main(String[] args) {
        System.out.println("== 04-tools ==");
        // Reflection returns methods in no guaranteed order, so sort before printing.
        System.out.println("tool specs:     " + ToolSpecifications.toolSpecificationsFrom(ShopTools.class).stream()
                .map(s -> s.name()).sorted().toList());

        ShopTools tools = new ShopTools();
        ToolsBasics.ShopAgent agent = ToolsBasics.agent(ToolsBasics.model(), tools);
        System.out.println("one tool:       " + agent.chat("Convert 100 USD to EUR"));
        System.out.println("parallel:       " + agent.chat("Where are my orders A-1001 and A-1002?"));
        Result<String> chained = agent.chatWithResult("Convert the total of order A-1001 to EUR");
        System.out.println("sequential:     " + chained.content() + " (" + chained.toolExecutions().size() + " tool calls)");
        System.out.println("tool error:     " + agent.chat("Where is order Z-9999?"));

        ToolsBasics.ShopAgent hardened = ToolsBasics.hardenedAgent(ToolsBasics.model(), new ShopTools(), 2);
        System.out.println("sanitised:      " + hardened.chat("Where is order Z-9999?"));
        System.out.println("hallucinated:   " + hardened.chat("Please teleport my bike"));
        System.out.println("bad arguments:  " + hardened.chat("Status with broken arguments please"));
        try {
            hardened.chat("Convert the total of order A-1001 to EUR");
        } catch (RuntimeException e) {
            System.out.println("round-trip cap: " + e.getMessage());
        }
        Result<String> immediate = agent.chatWithResult("Please book a repair for my brakes");
        System.out.println("IMMEDIATE:      content=" + immediate.content() + " tool result="
                + immediate.toolExecutions().get(0).result());

        FakeChatModel lowLevel = ToolsBasics.model();
        List<ChatMessage> transcript = ManualToolLoop.run(lowLevel, new ShopTools(), "Convert 100 USD to GBP", 5);
        System.out.println("manual loop:    " + transcript.size() + " messages, answer="
                + ((AiMessage) transcript.get(transcript.size() - 1)).text());
        System.out.println("calls:          " + tools.calls());
    }
}
