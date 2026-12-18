package com.tutorials.langchain4j.fakes;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;

import java.util.Set;

/**
 * STAND-IN, not a LangChain4j class: a deterministic {@link StreamingChatModel} that reuses the
 * rules of a {@link FakeChatModel} and streams the reply one word at a time.
 *
 * <p>Differences from a real provider, on purpose: callbacks run synchronously on the calling
 * thread (real providers call back on an HTTP client thread), so tests need no waiting. Tool calls
 * are emitted as {@code onCompleteToolCall} events before {@code onCompleteResponse}. Cancelling
 * through the {@link StreamingHandle} stops the stream: no further partials and no completion.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class FakeStreamingChatModel implements StreamingChatModel {

    private final FakeChatModel brain;
    private final List<ChatRequest> requests = new CopyOnWriteArrayList<>();

    /** @param brain the rules to answer with (its recorded requests are not touched) */
    public FakeStreamingChatModel(FakeChatModel brain) {
        this.brain = brain;
    }

    @Override
    public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
        requests.add(request);
        ChatResponse response = brain.toResponse(request, brain.answer(request));
        AiMessage message = response.aiMessage();
        Handle handle = new Handle();
        List<String> words = Words.tokens(message.text());
        for (int i = 0; i < words.size(); i++) {
            if (handle.isCancelled()) {
                return; // a cancelled stream never completes
            }
            String chunk = i == 0 ? words.get(i) : " " + words.get(i);
            handler.onPartialResponse(new PartialResponse(chunk), new PartialResponseContext(handle));
        }
        if (handle.isCancelled()) {
            return;
        }
        if (message.hasToolExecutionRequests()) {
            List<ToolExecutionRequest> calls = message.toolExecutionRequests();
            for (int i = 0; i < calls.size(); i++) {
                handler.onCompleteToolCall(new CompleteToolCall(i, calls.get(i)));
            }
        }
        handler.onCompleteResponse(response);
    }

    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return brain.defaultRequestParameters();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return brain.supportedCapabilities();
    }

    /** Every request this model received, oldest first. */
    public List<ChatRequest> requests() {
        return List.copyOf(requests);
    }

    private static final class Handle implements StreamingHandle {
        private volatile boolean cancelled;

        @Override
        public void cancel() {
            cancelled = true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }
    }
}
