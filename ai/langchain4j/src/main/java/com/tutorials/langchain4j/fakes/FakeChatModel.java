package com.tutorials.langchain4j.fakes;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.DefaultChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;

/**
 * STAND-IN, not a LangChain4j class: a deterministic {@link ChatModel} for offline lessons and tests.
 *
 * <p>It implements the same extension point as every real provider in 1.x: {@link #doChat(ChatRequest)}.
 * The interface's {@code chat(...)} methods merge {@link #defaultRequestParameters()} with the
 * request, notify {@link ChatModelListener}s and then call {@code doChat}. Replies come from an
 * ordered list of {@link Rule}s; the first rule that answers wins. Like a real model it:
 * <ul>
 *   <li>returns {@code ToolExecutionRequest}s (finish reason {@code TOOL_EXECUTION}) and stops; the
 *       caller (AiServices) runs the tools and calls again with the results,</li>
 *   <li>honours {@code maxOutputTokens} (truncates, finish reason {@code LENGTH}) and
 *       {@code stopSequences},</li>
 *   <li>reports token usage (one word = one token),</li>
 *   <li>ignores {@code temperature}: the fake is always "temperature 0".</li>
 * </ul>
 * Every request is recorded, so tests can assert on exactly what reached the model.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class FakeChatModel implements ChatModel {

    private final List<Rule> rules;
    private final String fallback;
    private final Set<Capability> capabilities;
    private final ChatRequestParameters defaults;
    private final List<ChatModelListener> listeners;
    private final List<ChatRequest> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger responseCounter = new AtomicInteger();

    private FakeChatModel(Builder builder) {
        this.rules = List.copyOf(builder.rules);
        this.fallback = builder.fallback;
        this.capabilities = builder.jsonSchema ? Set.of(Capability.RESPONSE_FORMAT_JSON_SCHEMA) : Set.of();
        this.defaults = builder.defaults;
        this.listeners = List.copyOf(builder.listeners);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** A model that only knows the given rules and answers {@code "I do not know."} otherwise. */
    public static FakeChatModel withRules(Rule... rules) {
        return builder().rules(List.of(rules)).build();
    }

    /** A model that replies with these texts in order (the last one repeats). Good for retry demos. */
    public static FakeChatModel scripted(String... replies) {
        AtomicInteger next = new AtomicInteger();
        return withRules(r -> Optional.of(AiMessage.from(replies[Math.min(next.getAndIncrement(), replies.length - 1)])));
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {
        requests.add(request);
        return toResponse(request, answer(request));
    }

    /** Runs the rules (no recording, no listeners); shared with {@link FakeStreamingChatModel}. */
    AiMessage answer(ChatRequest request) {
        for (Rule rule : rules) {
            Optional<AiMessage> reply = rule.reply(request);
            if (reply.isPresent()) {
                return reply.get();
            }
        }
        return AiMessage.from(fallback);
    }

    /** Applies stop sequences / max tokens and wraps the reply the way a provider would. */
    ChatResponse toResponse(ChatRequest request, AiMessage reply) {
        FinishReason finishReason = reply.hasToolExecutionRequests() ? FinishReason.TOOL_EXECUTION : FinishReason.STOP;
        String text = reply.text();
        if (text != null && !reply.hasToolExecutionRequests()) {
            if (request.stopSequences() != null) {
                for (String stop : request.stopSequences()) {
                    int at = text.indexOf(stop);
                    if (at >= 0) {
                        text = text.substring(0, at).stripTrailing();
                    }
                }
            }
            Integer max = request.maxOutputTokens();
            List<String> tokens = Words.tokens(text);
            if (max != null && tokens.size() > max) {
                text = String.join(" ", tokens.subList(0, max));
                finishReason = FinishReason.LENGTH;
            }
            reply = reply.withText(text);
        }
        int input = request.messages().stream().map(Requests::text).mapToInt(Words::count).sum();
        int output = Words.count(Requests.text(reply));
        return ChatResponse.builder()
                .aiMessage(reply)
                .id("fake-" + responseCounter.incrementAndGet())
                .modelName(request.modelName() != null ? request.modelName() : "fake-model")
                .tokenUsage(new TokenUsage(input, output))
                .finishReason(finishReason)
                .build();
    }

    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return defaults;
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return capabilities;
    }

    @Override
    public List<ChatModelListener> listeners() {
        return listeners;
    }

    /** Every request this model received, oldest first. */
    public List<ChatRequest> requests() {
        return List.copyOf(requests);
    }

    /** The most recent request. */
    public ChatRequest lastRequest() {
        return requests.get(requests.size() - 1);
    }

    /** Messages of the most recent request. */
    public List<ChatMessage> lastMessages() {
        return lastRequest().messages();
    }

    /** Forgets recorded requests (rules and counters are kept). */
    public void clearRequests() {
        requests.clear();
    }

    /** Builder for {@link FakeChatModel}. */
    public static final class Builder {
        private final List<Rule> rules = new ArrayList<>();
        private String fallback = "I do not know.";
        private boolean jsonSchema;
        private ChatRequestParameters defaults = DefaultChatRequestParameters.EMPTY;
        private final List<ChatModelListener> listeners = new ArrayList<>();

        public Builder rule(Rule rule) {
            rules.add(rule);
            return this;
        }

        public Builder rules(List<Rule> more) {
            rules.addAll(more);
            return this;
        }

        public Builder fallback(String fallback) {
            this.fallback = fallback;
            return this;
        }

        /** Declare {@link Capability#RESPONSE_FORMAT_JSON_SCHEMA}, like OpenAI or Gemini do. */
        public Builder supportsJsonSchema(boolean jsonSchema) {
            this.jsonSchema = jsonSchema;
            return this;
        }

        /** Defaults merged into every request (request values win), like a provider's builder options. */
        public Builder defaultRequestParameters(ChatRequestParameters defaults) {
            this.defaults = defaults;
            return this;
        }

        public Builder listener(ChatModelListener listener) {
            listeners.add(listener);
            return this;
        }

        public FakeChatModel build() {
            return new FakeChatModel(this);
        }
    }
}
