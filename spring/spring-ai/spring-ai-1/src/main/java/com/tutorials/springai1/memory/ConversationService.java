package com.tutorials.springai1.memory;

import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.stereotype.Service;

/**
 * Chat memory: LLMs are stateless, so "remembering" means re-sending earlier turns.
 *
 * <p>{@link ChatMemory} stores messages per conversation id; Spring Boot auto-configures a
 * {@code MessageWindowChatMemory} (keeps the last 20 messages) over an
 * {@code InMemoryChatMemoryRepository}; a JDBC/Cassandra/Neo4j repository makes it durable.
 * {@link MessageChatMemoryAdvisor} loads the history into the prompt before the call and saves the
 * new user and assistant messages after it. The conversation id is an advisor parameter, so one
 * client serves every user.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class ConversationService {

    private final ChatClient chatClient;

    private final ChatMemory chatMemory;

    /**
     * Creates the service.
     *
     * @param builder    ChatClient builder
     * @param chatMemory auto-configured chat memory (MessageWindowChatMemory)
     */
    public ConversationService(ChatClient.Builder builder, ChatMemory chatMemory) {
        this.chatMemory = chatMemory;
        this.chatClient = builder
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                .build();
    }

    /**
     * One turn of a conversation.
     *
     * @param conversationId which conversation (user session, chat thread, ...)
     * @param message        what the user says
     * @return the answer, which may use earlier turns of the same conversation
     */
    public String chat(String conversationId, String message) {
        return chatClient.prompt()
                .user(message)
                // ChatMemory.CONVERSATION_ID is the advisor parameter the memory advisor reads.
                // In 1.1 it is required: there is no default conversation id any more.
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                .call()
                .content();
    }

    /**
     * The stored messages of a conversation (user and assistant turns, oldest first).
     *
     * @param conversationId which conversation
     * @return the remembered messages
     */
    public List<Message> history(String conversationId) {
        return chatMemory.get(conversationId);
    }

    /**
     * Forgets a conversation, e.g. when the user logs out.
     *
     * @param conversationId which conversation
     */
    public void forget(String conversationId) {
        chatMemory.clear(conversationId);
    }
}
