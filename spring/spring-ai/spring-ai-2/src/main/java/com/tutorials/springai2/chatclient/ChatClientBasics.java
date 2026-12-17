package com.tutorials.springai2.chatclient;

import java.util.List;

import reactor.core.publisher.Flux;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;

/**
 * The ChatClient fluent API: the main entry point of Spring AI since 1.0.
 *
 * <p>{@code ChatClient} sits on top of a {@code ChatModel}. The model is the low-level, provider
 * specific "send a Prompt, get a ChatResponse" interface; the client adds a fluent builder for
 * messages, default system text, options, advisors, tools and structured output. Spring Boot
 * auto-configures a prototype {@code ChatClient.Builder} bean for the app's {@code ChatModel}; you
 * build one client per use case with its own defaults.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class ChatClientBasics {

    /** Plain client: no defaults, used for the simplest calls. */
    private final ChatClient plain;

    /** Client with a default system message: every request starts with the librarian persona. */
    private final ChatClient librarian;

    /**
     * Builds two clients from the auto-configured builder.
     *
     * @param builder prototype-scoped builder; each injection point gets a fresh instance
     */
    public ChatClientBasics(ChatClient.Builder builder) {
        // build() snapshots the builder's defaults; clone() lets us derive a second client
        // without the first one's settings leaking into it.
        this.plain = builder.clone().build();
        this.librarian = builder.clone()
                // A default system text with a {tone} placeholder, filled by a default parameter.
                // Templates use StringTemplate syntax: {name} is replaced when the prompt is built.
                .defaultSystem(s -> s.text("You are a {tone} librarian. Keep answers short.").param("tone", "friendly"))
                .build();
    }

    /**
     * The one-liner: user text in, answer text out.
     *
     * @param question the user's question
     * @return the model's answer
     */
    public String ask(String question) {
        return plain.prompt().user(question).call().content();
    }

    /**
     * Same question through the client whose default system message sets a persona.
     *
     * @param question the user's question
     * @return the answer, which the fake model prefixes with the persona it read from the system message
     */
    public String askLibrarian(String question) {
        return librarian.prompt().user(question).call().content();
    }

    /**
     * Overrides the system message for a single call; per-request values win over defaults.
     *
     * @param persona  description such as "strict archivist"
     * @param question the user's question
     * @return the answer
     */
    public String askAs(String persona, String question) {
        return plain.prompt()
                .system("You are a " + persona + ".")
                .user(question)
                .call()
                .content();
    }

    /**
     * Returns the whole {@link ChatResponse} instead of just text: metadata such as the model
     * name, token usage and finish reason live there.
     *
     * @param question the user's question
     * @return the full response
     */
    public ChatResponse askForResponse(String question) {
        return plain.prompt()
                .user(question)
                // Options per request. 2.x change: options(...) takes a BUILDER (a "customizer"), not
                // built options. ChatClient starts from chatModel.getOptions().mutate() and combines
                // this builder into it, so only the values set here change for this call.
                .options(ChatOptions.builder().temperature(0.2).maxTokens(200))
                .call()
                .chatResponse();
    }

    /**
     * Sends an explicit list of messages, e.g. a conversation the caller stored itself. The order
     * matters: system first, then alternating user/assistant turns, the new user turn last.
     *
     * @param history earlier turns as user/assistant pairs
     * @param question the new question
     * @return the answer
     */
    public String askWithHistory(List<Message> history, String question) {
        return plain.prompt().messages(history).user(question).call().content();
    }

    /**
     * Uses the lower-level {@link Prompt} object directly; useful when a Prompt was built elsewhere
     * (for example by a {@code PromptTemplate}).
     *
     * @param question the user's question
     * @return the answer
     */
    public String askWithPrompt(String question) {
        Prompt prompt = new Prompt(List.of(new SystemMessage("You are a helpful assistant."), new UserMessage(question)));
        return plain.prompt(prompt).call().content();
    }

    /**
     * Streams the answer piece by piece. With a real provider the first words arrive before the
     * model has finished; the fake emits one word per chunk.
     *
     * @param question the user's question
     * @return a stream of text chunks; concatenated they form the full answer
     */
    public Flux<String> stream(String question) {
        return plain.prompt().user(question).stream().content();
    }

    /**
     * Builds a two-turn history: a convenience for callers of {@link #askWithHistory(List, String)}.
     *
     * @param userTurn      what the user said before
     * @param assistantTurn what the assistant answered
     * @return the two messages in order
     */
    public static List<Message> history(String userTurn, String assistantTurn) {
        return List.of(new UserMessage(userTurn), new AssistantMessage(assistantTurn));
    }

    /**
     * Why did the model stop? New in 2.1: {@link FinishReasonCategory} maps each provider's raw
     * finish reason ("stop", "end_turn", "STOP", "length", "max_tokens", "content_filter", ...) onto
     * one portable enum, so code can react to truncation or filtering without provider-specific
     * string checks. The raw string is still available through {@code getFinishReason()}.
     *
     * @param question the user's question
     * @return the category of the first generation (COMPLETED for a normal answer)
     */
    public FinishReasonCategory finishReasonOf(String question) {
        ChatResponse response = plain.prompt().user(question).call().chatResponse();
        // ChatResponse.hasFinishReasonCategory(...) answers "did ANY generation stop for this reason?";
        // here we read the category of the first (and, with our fake, only) generation.
        return response.getResult().getMetadata().getFinishReasonCategory();
    }
}
