package com.tutorials.langchain4j.lesson05_chatmemory;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.fakes.Rules;
import com.tutorials.langchain4j.fakes.WordTokenCountEstimator;

import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.memory.chat.TokenWindowChatMemory;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;

/**
 * Lesson 05: chat memory. A model is stateless; "memory" is the list of earlier messages that the
 * AI service re-sends on every call. The memory decides which messages survive (window by count or
 * by tokens) and the store decides where they live.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class ChatMemoryBasics {

    /** One shared conversation. */
    @SystemMessage("You are a friendly assistant that remembers what users tell you.")
    public interface Assistant {
        String chat(String message);
    }

    /** One conversation per user: the @MemoryId argument selects the memory. */
    @SystemMessage("You are a friendly assistant that remembers what users tell you.")
    public interface MultiUserAssistant {
        String chat(@MemoryId String userId, @UserMessage String message);
    }

    private static final Pattern NAME = Pattern.compile("my name is (\\w+)", Pattern.CASE_INSENSITIVE);

    private ChatMemoryBasics() {
    }

    /** The fake only knows what is in the request: once the name is evicted, it is forgotten. */
    public static FakeChatModel model() {
        return FakeChatModel.builder()
                .rule(Rules.when(r -> NAME.matcher(Requests.lastUserText(r)).find(),
                        r -> "Nice to meet you, " + name(Requests.lastUserText(r)).orElseThrow() + "."))
                .rule(Rules.when(r -> Requests.lastUserLower(r).contains("what is my name"), ChatMemoryBasics::recall))
                .fallback("Noted.")
                .build();
    }

    private static String recall(ChatRequest request) {
        List<String> users = Requests.userTexts(request);
        for (int i = users.size() - 1; i >= 0; i--) {
            Optional<String> name = name(users.get(i));
            if (name.isPresent()) {
                return "Your name is " + name.get() + ".";
            }
        }
        return "I do not know your name yet.";
    }

    private static Optional<String> name(String text) {
        Matcher m = NAME.matcher(text);
        return m.find() ? Optional.of(m.group(1)) : Optional.empty();
    }

    /** Keeps the last {@code maxMessages} messages; the system message is never evicted. */
    public static ChatMemory window(int maxMessages) {
        return MessageWindowChatMemory.withMaxMessages(maxMessages);
    }

    /** Keeps as many recent messages as fit in {@code maxTokens} (counted by the estimator). */
    public static ChatMemory tokenWindow(int maxTokens) {
        return TokenWindowChatMemory.withMaxTokens(maxTokens, new WordTokenCountEstimator());
    }

    public static Assistant assistant(FakeChatModel model, ChatMemory memory) {
        return AiServices.builder(Assistant.class).chatModel(model).chatMemory(memory).build();
    }

    /**
     * A provider creates one memory per id, lazily. With a store, the memory object is only a view:
     * the messages live in the store, so they survive restarts and can be shared between instances.
     */
    public static ChatMemoryProvider provider(ChatMemoryStore store, int maxMessages) {
        return memoryId -> MessageWindowChatMemory.builder()
                .id(memoryId)
                .maxMessages(maxMessages)
                .chatMemoryStore(store)
                .build();
    }

    public static MultiUserAssistant multiUser(FakeChatModel model, ChatMemoryProvider provider) {
        return AiServices.builder(MultiUserAssistant.class).chatModel(model).chatMemoryProvider(provider).build();
    }
}
