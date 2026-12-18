package com.tutorials.langchain4j.lesson05_chatmemory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;

/**
 * Lesson 05: a {@link ChatMemoryStore} that keeps each conversation as a JSON string in a map.
 *
 * <p>Storing JSON (not the message objects) on purpose: that is what a database, Redis or a file
 * would hold, so this class shows the real persistence format and catches serialisation problems in
 * unit tests. The memory calls {@code updateMessages} with the full, already-windowed list after
 * every change: a store replaces, it never appends.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class MapChatMemoryStore implements ChatMemoryStore {

    private final Map<Object, String> conversations = new ConcurrentHashMap<>();

    @Override
    public List<ChatMessage> getMessages(Object memoryId) {
        String json = conversations.get(memoryId);
        return json == null ? List.of() : ChatMessageDeserializer.messagesFromJson(json);
    }

    @Override
    public void updateMessages(Object memoryId, List<ChatMessage> messages) {
        conversations.put(memoryId, ChatMessageSerializer.messagesToJson(messages));
    }

    @Override
    public void deleteMessages(Object memoryId) {
        conversations.remove(memoryId);
    }

    /** The raw JSON of one conversation, as it would sit in a database column. */
    public String rawJson(Object memoryId) {
        return conversations.get(memoryId);
    }
}
