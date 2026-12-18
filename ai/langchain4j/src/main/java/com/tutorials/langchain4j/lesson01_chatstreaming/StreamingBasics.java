package com.tutorials.langchain4j.lesson01_chatstreaming;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.FakeStreamingChatModel;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;

/**
 * Lesson 01, part two: {@link StreamingChatModel} and the {@link StreamingChatResponseHandler}.
 *
 * <p>A streaming call returns immediately; the result arrives as callbacks. Exactly one of
 * {@code onCompleteResponse} or {@code onError} is called at the end (unless the stream is
 * cancelled, then neither). With a real provider the callbacks run on another thread, so the
 * caller bridges them to a {@link CompletableFuture}, as {@link CollectingHandler} does.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class StreamingBasics {

    private StreamingBasics() {
    }

    /** The streaming twin of {@link ChatBasics#model}: same rules, streamed word by word. */
    public static FakeStreamingChatModel model() {
        FakeChatModel brain = ChatBasics.model(null);
        return new FakeStreamingChatModel(brain);
    }

    /** What a stream produced. {@code response} is null when the stream was cancelled. */
    public record StreamResult(List<String> partials, ChatResponse response, boolean cancelled) {

        /** The text the user saw, glued from the partials. */
        public String text() {
            return String.join("", partials);
        }
    }

    /**
     * Collects partial responses and completes a future at the end. {@code cancelAfter} > 0 cancels
     * the stream after that many partials through the {@code StreamingHandle} (new in 1.x), which is
     * how you stop paying for tokens the user no longer wants.
     */
    public static final class CollectingHandler implements StreamingChatResponseHandler {
        private final List<String> partials = new ArrayList<>();
        private final CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        private final int cancelAfter;
        private volatile boolean cancelled;

        public CollectingHandler(int cancelAfter) {
            this.cancelAfter = cancelAfter;
        }

        // Override the context-aware variant; the plain onPartialResponse(String) is its default delegate.
        @Override
        public void onPartialResponse(PartialResponse partial, PartialResponseContext context) {
            partials.add(partial.text());
            if (cancelAfter > 0 && partials.size() >= cancelAfter) {
                cancelled = true;
                context.streamingHandle().cancel();
                done.complete(null); // nobody else will complete it
            }
        }

        @Override
        public void onCompleteResponse(ChatResponse response) {
            done.complete(response);
        }

        @Override
        public void onError(Throwable error) {
            done.completeExceptionally(error);
        }

        /** Waits for the end of the stream (with a timeout: never block forever on a network stream). */
        public StreamResult await() {
            try {
                ChatResponse response = done.get(10, TimeUnit.SECONDS);
                return new StreamResult(List.copyOf(partials), response, cancelled);
            } catch (Exception e) {
                throw new IllegalStateException("stream failed", e);
            }
        }
    }

    /** Streams one question; {@code cancelAfter} 0 means read to the end. */
    public static StreamResult stream(StreamingChatModel model, String question, int cancelAfter) {
        CollectingHandler handler = new CollectingHandler(cancelAfter);
        model.chat(ChatRequest.builder().messages(UserMessage.from(question)).build(), handler);
        return handler.await();
    }
}
