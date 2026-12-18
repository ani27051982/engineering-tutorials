package com.tutorials.langchain4j.lesson01_chatstreaming;

import com.tutorials.langchain4j.fakes.FakeChatModel;

import dev.langchain4j.model.chat.response.ChatResponse;

/**
 * Lesson 01 entry point: prints a short, deterministic tour of ChatModel and StreamingChatModel.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class ChatAndStreamingDemo {

    private ChatAndStreamingDemo() {
    }

    public static void main(String[] args) {
        ChatBasics.RecordingListener listener = new ChatBasics.RecordingListener();
        FakeChatModel model = ChatBasics.model(listener);

        System.out.println("== 01-chat-and-streaming ==");
        System.out.println("chat(String):        " + ChatBasics.ask(model, "What is the capital of France?"));

        ChatResponse pirate = ChatBasics.askAs(model, "You are a pirate.", "What is the capital of France?");
        System.out.println("system message:      " + pirate.aiMessage().text()
                + " [finish=" + pirate.finishReason() + ", tokens=" + pirate.tokenUsage().totalTokenCount() + "]");

        ChatResponse cut = ChatBasics.askWithParameters(model, "What is LangChain4j?", 6);
        System.out.println("maxOutputTokens=6:   " + cut.aiMessage().text() + " [finish=" + cut.finishReason() + "]");
        System.out.println("merged parameters:   model=" + model.lastRequest().modelName()
                + " temperature=" + model.lastRequest().temperature());

        StreamingBasics.StreamResult full = StreamingBasics.stream(StreamingBasics.model(), "What is LangChain4j?", 0);
        System.out.println("streamed partials:   " + full.partials().size() + " -> " + full.text());

        StreamingBasics.StreamResult cancelled = StreamingBasics.stream(StreamingBasics.model(), "What is LangChain4j?", 3);
        System.out.println("cancelled after 3:   '" + cancelled.text() + "' complete=" + (cancelled.response() != null));

        listener.events().forEach(e -> System.out.println("listener:            " + e));
    }
}
