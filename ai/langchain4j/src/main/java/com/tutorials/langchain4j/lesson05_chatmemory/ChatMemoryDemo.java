package com.tutorials.langchain4j.lesson05_chatmemory;

import com.tutorials.langchain4j.fakes.FakeChatModel;

import dev.langchain4j.memory.ChatMemory;

/**
 * Lesson 05 entry point.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class ChatMemoryDemo {

    private ChatMemoryDemo() {
    }

    public static void main(String[] args) {
        System.out.println("== 05-chat-memory ==");
        FakeChatModel model = ChatMemoryBasics.model();

        ChatMemory roomy = ChatMemoryBasics.window(10);
        ChatMemoryBasics.Assistant remembers = ChatMemoryBasics.assistant(model, roomy);
        remembers.chat("Hi, my name is Ana");
        System.out.println("window(10):       " + remembers.chat("What is my name?") + " [" + roomy.messages().size() + " messages kept]");

        ChatMemory tiny = ChatMemoryBasics.window(3);
        ChatMemoryBasics.Assistant forgets = ChatMemoryBasics.assistant(model, tiny);
        forgets.chat("Hi, my name is Ana");
        forgets.chat("I ride a gravel bike");
        System.out.println("window(3):        " + forgets.chat("What is my name?") + " [" + tiny.messages().size() + " messages kept]");

        ChatMemory tokens = ChatMemoryBasics.tokenWindow(40);
        ChatMemoryBasics.Assistant byTokens = ChatMemoryBasics.assistant(model, tokens);
        byTokens.chat("Hi, my name is Ana");
        byTokens.chat("I ride a gravel bike with wide tyres and I like long rides on weekends");
        System.out.println("tokenWindow(40):  " + byTokens.chat("What is my name?") + " [" + tokens.messages().size() + " messages kept]");

        MapChatMemoryStore store = new MapChatMemoryStore();
        ChatMemoryBasics.MultiUserAssistant multi = ChatMemoryBasics.multiUser(model, ChatMemoryBasics.provider(store, 20));
        multi.chat("ana", "My name is Ana");
        multi.chat("ben", "My name is Ben");
        System.out.println("@MemoryId ana:    " + multi.chat("ana", "What is my name?"));
        System.out.println("@MemoryId ben:    " + multi.chat("ben", "What is my name?"));

        // A brand-new service instance over the same store still remembers: the store is the memory.
        ChatMemoryBasics.MultiUserAssistant restarted = ChatMemoryBasics.multiUser(model, ChatMemoryBasics.provider(store, 20));
        System.out.println("after restart:    " + restarted.chat("ana", "What is my name?"));
        System.out.println("stored JSON:      " + store.rawJson("ben").substring(0, 60) + "...");
    }
}
