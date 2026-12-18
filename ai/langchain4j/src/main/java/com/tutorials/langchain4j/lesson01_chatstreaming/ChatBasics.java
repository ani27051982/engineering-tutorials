package com.tutorials.langchain4j.lesson01_chatstreaming;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.fakes.Rules;

import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;

/**
 * Lesson 01: the low-level {@link ChatModel} API, without any AI service on top.
 *
 * <p>Three ways to call a model, from convenient to explicit:
 * <ol>
 *   <li>{@code chat(String)}: one user message in, text out. Loses token usage and finish reason.</li>
 *   <li>{@code chat(ChatMessage...)}: you build the conversation, you get a full {@link ChatResponse}.</li>
 *   <li>{@code chat(ChatRequest)}: messages plus per-request {@link ChatRequestParameters}.</li>
 * </ol>
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class ChatBasics {

    /** Short answer the fake gives about LangChain4j (twenty words, handy for the max-tokens demo). */
    public static final String LANGCHAIN4J_ANSWER = "LangChain4j is a Java library for LLM apps. "
            + "One ChatModel interface hides each provider. AI services, tools, memory and RAG build on it.";

    private ChatBasics() {
    }

    /**
     * The lesson's offline model. A pirate system message changes the style, which proves the
     * system message really reaches the model.
     *
     * @param listener optional observer (may be null)
     */
    public static FakeChatModel model(ChatModelListener listener) {
        FakeChatModel.Builder builder = FakeChatModel.builder()
                .rule(Rules.when(r -> Requests.systemText(r).toLowerCase(Locale.ROOT).contains("pirate"),
                        r -> "Arr, " + answer(Requests.lastUserLower(r))))
                .rule(Rules.when(r -> true, r -> answer(Requests.lastUserLower(r))))
                // defaults the provider builder would hold; per-request values override them
                .defaultRequestParameters(ChatRequestParameters.builder()
                        .modelName("fake-small")
                        .temperature(0.7)
                        .build());
        if (listener != null) {
            builder.listener(listener);
        }
        return builder.build();
    }

    private static String answer(String question) {
        if (question.contains("langchain4j")) {
            return LANGCHAIN4J_ANSWER;
        }
        if (question.contains("capital of france")) {
            return "Paris is the capital of France.";
        }
        return "I do not know.";
    }

    /** Style 1: the one-liner. Convenient, but you lose metadata. */
    public static String ask(ChatModel model, String question) {
        return model.chat(question);
    }

    /** Style 2: explicit messages; the response carries token usage and finish reason. */
    public static ChatResponse askAs(ChatModel model, String systemPrompt, String question) {
        return model.chat(SystemMessage.from(systemPrompt), UserMessage.from(question));
    }

    /**
     * Style 3: a full {@link ChatRequest}. Parameters set here override the model's defaults
     * field by field ({@code defaultRequestParameters().overrideWith(request.parameters())}).
     */
    public static ChatResponse askWithParameters(ChatModel model, String question, int maxOutputTokens) {
        ChatRequest request = ChatRequest.builder()
                .messages(UserMessage.from(question))
                .parameters(ChatRequestParameters.builder()
                        .temperature(0.0)            // overrides the default 0.7
                        .maxOutputTokens(maxOutputTokens)
                        .stopSequences(List.of("\n\n"))
                        .build())
                .build();
        return model.chat(request);
    }

    /**
     * A {@link ChatModelListener}: the hook for logging, metrics and tracing. It sees the final
     * request (after defaults were merged) and every response or error.
     */
    public static final class RecordingListener implements ChatModelListener {
        private final List<String> events = new ArrayList<>();

        @Override
        public void onRequest(ChatModelRequestContext context) {
            ChatRequest request = context.chatRequest();
            events.add("request model=" + request.modelName() + " temperature=" + request.temperature()
                    + " messages=" + request.messages().size());
        }

        @Override
        public void onResponse(ChatModelResponseContext context) {
            ChatResponse response = context.chatResponse();
            events.add("response finish=" + response.finishReason() + " tokens=" + response.tokenUsage().totalTokenCount());
        }

        public List<String> events() {
            return List.copyOf(events);
        }
    }
}
