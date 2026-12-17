package com.tutorials.springai1.fake;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import reactor.core.publisher.Flux;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolExecutionEligibilityPredicate;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionEligibilityPredicate;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * A deterministic, offline {@link ChatModel}: answers come from an ordered list of {@link ReplyRule}s
 * instead of a neural network, so tests can assert exact strings and no API key is ever needed.
 *
 * <p>Apart from "thinking", it behaves like a Spring AI 1.x provider (compare with
 * {@code OpenAiChatModel} 1.1): it reports usage and a finish reason, supports streaming, and, the
 * important part for 1.x, <b>it runs the tool-calling loop itself</b>. When a rule answers with tool
 * calls and internal tool execution is enabled, the model asks the {@link ToolCallingManager} to
 * run the tools, appends the results to the conversation and calls itself again. In Spring AI 2.x
 * that loop moved out of every model into the {@code ToolCallingAdvisor}; see the spring-ai-2 module.
 *
 * @author Animesh Kumar Dubey
 */
public class FakeChatModel implements ChatModel {

    /** Model name reported in response metadata, like "gpt-4o" would be for OpenAI. */
    public static final String MODEL_NAME = "fake-keyword-model";

    /** Safety net: a buggy rule that keeps asking for tools must not loop forever. */
    private static final int MAX_TOOL_ROUNDS = 5;

    private final List<ReplyRule> rules;

    private final ToolCallingManager toolCallingManager;

    /** Decides whether a response needs tool execution (tool calls present and execution enabled). */
    private final ToolExecutionEligibilityPredicate toolExecutionEligibility = new DefaultToolExecutionEligibilityPredicate();

    /** Default options; ToolCallingChatOptions so ChatClient can attach tools to a copy of them. */
    private final ToolCallingChatOptions defaultOptions;

    /** Counts model invocations (each tool round counts) so tests can see what happened. */
    private final AtomicInteger calls = new AtomicInteger();

    /**
     * Creates the model.
     *
     * @param rules              reply rules, asked in order; the last one should always answer
     * @param toolCallingManager runs tool callbacks and builds the follow-up conversation
     */
    public FakeChatModel(List<ReplyRule> rules, ToolCallingManager toolCallingManager) {
        this.rules = List.copyOf(rules);
        this.toolCallingManager = toolCallingManager;
        // Providers expose their own options class (OpenAiChatOptions, ...). A ToolCallingChatOptions
        // default matters: ChatClient copies the model's default options for every request and only
        // attaches tool callbacks when those options can carry them.
        this.defaultOptions = ToolCallingChatOptions.builder().model(MODEL_NAME).temperature(0.0).build();
    }

    /**
     * Synchronous call: merge options, generate, and run the tool loop when needed.
     *
     * @param prompt messages plus (optional) runtime options
     * @return the final response after all tool rounds
     */
    @Override
    public ChatResponse call(Prompt prompt) {
        // Step 1, as in every 1.x provider: build the request prompt by merging runtime options
        // (set per call through ChatClient) with this model's defaults.
        Prompt requestPrompt = buildRequestPrompt(prompt);
        return internalCall(requestPrompt, null, 0);
    }

    /**
     * One generation, followed by tool execution and recursion when the model asked for tools.
     */
    private ChatResponse internalCall(Prompt prompt, ChatResponse previous, int round) {
        ChatResponse response = generate(prompt, previous);

        // Step 2: did the "model" ask for tools, and is the framework allowed to run them?
        // internalToolExecutionEnabled(false) in the options turns this off, so the caller gets the
        // raw tool-call request and can run the tools itself (user-controlled tool execution).
        if (round < MAX_TOOL_ROUNDS && toolExecutionEligibility.isToolExecutionRequired(prompt.getOptions(), response)) {
            ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, response);
            if (result.returnDirect()) {
                // @Tool(returnDirect = true): the tool output goes straight back to the caller,
                // the model never sees it. Useful for actions whose result needs no rewording.
                return ChatResponse.builder()
                        .from(response)
                        .generations(ToolExecutionResult.buildGenerations(result))
                        .build();
            }
            // Step 3: send the conversation (now ending with the tool results) back to the model.
            return internalCall(new Prompt(result.conversationHistory(), prompt.getOptions()), response, round + 1);
        }
        return response;
    }

    /**
     * Streaming call. The fake computes the full answer first, then emits it word by word, which is
     * what a client of a real streaming API observes: several small chunks, usage on the last one.
     *
     * @param prompt messages plus (optional) runtime options
     * @return a finite stream of partial responses
     */
    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        ChatResponse full = call(prompt);
        String text = full.getResult().getOutput().getText();
        String[] words = text == null ? new String[0] : text.split("(?<= )");
        List<ChatResponse> chunks = new ArrayList<>();
        for (int i = 0; i < words.length; i++) {
            boolean last = i == words.length - 1;
            ChatGenerationMetadata meta = ChatGenerationMetadata.builder().finishReason(last ? "STOP" : null).build();
            chunks.add(new ChatResponse(List.of(new Generation(new AssistantMessage(words[i]), meta)),
                    last ? full.getMetadata() : ChatResponseMetadata.builder().model(MODEL_NAME).build()));
        }
        return Flux.fromIterable(chunks);
    }

    /**
     * Returns a copy of the defaults, the same contract real providers follow (callers may mutate it).
     *
     * @return the default options (model name and temperature 0)
     */
    @Override
    public ChatOptions getDefaultOptions() {
        return defaultOptions.copy();
    }

    /**
     * Number of times the model generated an answer (each tool round counts once).
     *
     * @return invocation count since start-up
     */
    public int callCount() {
        return calls.get();
    }

    /** Runtime options win; when there are none the defaults apply. */
    private Prompt buildRequestPrompt(Prompt prompt) {
        ChatOptions options = prompt.getOptions() != null ? prompt.getOptions() : defaultOptions.copy();
        return new Prompt(prompt.getInstructions(), options);
    }

    /** Asks the rules for an answer and wraps it into a ChatResponse with metadata. */
    private ChatResponse generate(Prompt prompt, ChatResponse previous) {
        calls.incrementAndGet();
        // Tool definitions are what the model would receive as a JSON "tools" array.
        List<ToolDefinition> tools = prompt.getOptions() instanceof ToolCallingChatOptions tco
                ? toolCallingManager.resolveToolDefinitions(tco)
                : List.of();
        FakeRequest request = new FakeRequest(prompt, tools);
        AssistantMessage answer = rules.stream()
                .map(rule -> rule.reply(request))
                .flatMap(java.util.Optional::stream)
                .findFirst()
                .orElseGet(() -> new AssistantMessage("I have no answer for that."));

        // Finish reason as OpenAI would report it: TOOL_CALLS when the model wants tools.
        String finishReason = answer.hasToolCalls() ? "TOOL_CALLS" : "STOP";
        Generation generation = new Generation(answer,
                ChatGenerationMetadata.builder().finishReason(finishReason).build());

        // "Tokens" are words here: input = every message of the prompt, output = the answer.
        int promptTokens = prompt.getInstructions().stream().map(Message::getText).mapToInt(Words::count).sum();
        int completionTokens = answer.hasToolCalls()
                ? answer.getToolCalls().stream().mapToInt(tc -> Words.count(tc.arguments())).sum()
                : Words.count(answer.getText());
        Usage usage = accumulate(new DefaultUsage(promptTokens, completionTokens), previous);

        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .id("fake-" + calls.get())
                .model(MODEL_NAME)
                .usage(usage)
                .build();
        return new ChatResponse(List.of(generation), metadata);
    }

    /** Usage of a tool loop is the sum of all rounds, like UsageCalculator does for real providers. */
    private static Usage accumulate(Usage current, ChatResponse previous) {
        if (previous == null || previous.getMetadata() == null || previous.getMetadata().getUsage() == null) {
            return current;
        }
        Usage before = previous.getMetadata().getUsage();
        return new DefaultUsage(before.getPromptTokens() + current.getPromptTokens(),
                before.getCompletionTokens() + current.getCompletionTokens());
    }
}
