package com.tutorials.springai2.memory;

import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.stereotype.Service;

/**
 * Conversation memory the Spring AI 2.1 way: <b>session memory</b> instead of {@code ChatMemory}.
 *
 * <p>LLMs are stateless, so "remembering" means re-sending earlier turns. Spring AI 1.x did that with
 * {@code ChatMemory} (a mutable window of messages) and {@code MessageChatMemoryAdvisor}. Spring AI
 * 2.1 deprecates both for removal in 3.0 and replaces them with sessions: a {@link SessionService}
 * keeps every conversation as an <i>append-only log of events</i>, and the prompt is built from a
 * view of that log. Nothing is ever overwritten, a window or a compaction never splits a turn, and
 * tool calls and tool results are kept too (the old memory stored only user/assistant text).
 *
 * <p>{@link SessionAdvisors#builder(SessionService)} returns two advisors: a {@code SessionTurnAdvisor}
 * (finds or creates the session, records the turn, compacts a long one) and a
 * {@code SessionMemoryAdvisor} (replays the history into the prompt, stores the new messages). The
 * session id travels as an advisor parameter: {@link SessionAdvisors#session(String)} sets the same
 * key as the old {@code ChatMemory.CONVERSATION_ID}, so callers do not change.
 *
 * <p>The {@link SessionService} bean is auto-configured by {@code spring-ai-autoconfigure-model-session}
 * on top of the {@code SessionRepository} we declare in {@link SessionMemoryConfiguration}.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class ConversationService {

    /** Turns replayed into the prompt: 10 questions with their answers, the 20 messages 1.x kept. */
    static final int MAX_TURNS = 10;

    private final ChatClient chatClient;

    private final SessionService sessionService;

    /**
     * Creates the service.
     *
     * @param builder        ChatClient builder (prototype bean, so our defaults stay private to us)
     * @param sessionService auto-configured session service (event log per conversation)
     */
    public ConversationService(ChatClient.Builder builder, SessionService sessionService) {
        this.sessionService = sessionService;
        this.chatClient = builder
                // build() returns a List<Advisor>; defaultAdvisors(List) registers both of them.
                // Without compaction every turn since the start is sent (and paid for) again. This keeps
                // the last MAX_TURNS turns in the prompt; the event log still holds all of them.
                .defaultAdvisors(SessionAdvisors.builder(sessionService)
                        .compaction(new TurnCountTrigger(MAX_TURNS),
                                WindowCompactionStrategy.builder().lastTurns(MAX_TURNS).build())
                        .build())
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
                // Required on every request, exactly like ChatMemory.CONVERSATION_ID was in 1.1:
                // a missing id fails fast instead of mixing users into a "default" conversation.
                .advisors(SessionAdvisors.session(conversationId))
                .call()
                .content();
    }

    /**
     * The active messages of a conversation (what the next prompt would replay), oldest first.
     *
     * @param conversationId which conversation
     * @return the remembered messages, empty for an unknown conversation
     */
    public List<Message> history(String conversationId) {
        // Reading an unknown session is not an error for callers of this API: just "nothing yet".
        if (sessionService.findById(conversationId) == null) {
            return List.of();
        }
        return sessionService.getActiveMessages(conversationId);
    }

    /**
     * Forgets a conversation, e.g. when the user logs out (deletes the session and its events).
     *
     * @param conversationId which conversation
     */
    public void forget(String conversationId) {
        sessionService.delete(conversationId);
    }
}
