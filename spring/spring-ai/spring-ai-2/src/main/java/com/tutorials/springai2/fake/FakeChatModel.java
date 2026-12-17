package com.tutorials.springai2.fake;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import reactor.core.publisher.Flux;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * A deterministic, offline {@link ChatModel} written the Spring AI 2.x way: answers come from an
 * ordered list of {@link ReplyRule}s instead of a neural network, so tests can assert exact strings
 * and no API key is ever needed.
 *
 * <p>Compare with the spring-ai-1 version of this class, which ran the tool-calling loop itself.
 * Spring AI 2.0 removed that from every {@code ChatModel} ({@code internalToolExecutionEnabled} and
 * {@code ToolExecutionEligibilityPredicate} are gone). A 2.x model does exactly one round trip:
 * when it wants a tool it returns an {@link AssistantMessage} with tool calls and the finish reason
 * {@code TOOL_CALLS}; the {@code ToolCallingAdvisor} that {@code ChatClient} auto-registers runs the
 * tools and calls the model again. Code that uses the {@code ChatModel} directly drives that loop
 * itself with a {@link ToolCallingManager} (see {@code ToolCallingService.userControlledLoop}).
 *
 * <p>Two more 2.x contracts are followed here: options are <b>immutable</b> (change them with
 * {@code mutate()}), and the options of a {@link Prompt} <b>replace</b> the model's options instead of
 * being merged into them (merging is ChatClient's job, which starts from {@link #getOptions()}).
 *
 * @author Animesh Kumar Dubey
 */
public class FakeChatModel implements ChatModel {

    /** Model name reported in response metadata, like "gpt-4o" would be for OpenAI. */
    public static final String MODEL_NAME = "fake-keyword-model";

    /** The rules, asked in order; the first one that answers wins. */
    private final List<ReplyRule> rules;

    /** Only used to turn the tool callbacks in the options into tool definitions (name, schema). */
    private final ToolCallingManager toolCallingManager;

    /**
     * The model's own options. ToolCallingChatOptions matters: ChatClient builds every request's
     * options from {@code getOptions().mutate()}, and only a tool-calling options type can carry the
     * tool callbacks that {@code .tools(...)} adds.
     */
    private final ToolCallingChatOptions options;

    /** Counts model invocations (each tool round is a separate call in 2.x) so tests can see them. */
    private final AtomicInteger calls = new AtomicInteger();

    /**
     * Creates the model.
     *
     * @param rules              reply rules, asked in order; the last one should always answer
     * @param toolCallingManager resolves tool definitions from the tool callbacks in the options
     */
    public FakeChatModel(List<ReplyRule> rules, ToolCallingManager toolCallingManager) {
        this.rules = List.copyOf(rules);
        this.toolCallingManager = toolCallingManager;
        // 2.0 no longer sets a default temperature anywhere (1.x used 0.7); a provider's own default
        // applies. Our "provider" pins 0.0 because it is deterministic anyway.
        this.options = ToolCallingChatOptions.builder().model(MODEL_NAME).temperature(0.0).build();
    }

    /**
     * Synchronous call: exactly one generation. If the rules decide that a tool is needed, the
     * response carries tool calls and it is up to the caller (ToolCallingAdvisor or your own loop)
     * to run them and call again.
     *
     * @param prompt messages plus (optional) options that replace this model's options
     * @return one response, possibly asking for tools
     */
    @Override
    public ChatResponse call(Prompt prompt) {
        // 2.x "replace, don't merge": the prompt's options win as a whole, otherwise ours apply.
        ChatOptions effective = prompt.getOptions() != null ? prompt.getOptions() : this.options;
        return generate(new Prompt(prompt.getInstructions(), effective));
    }

    /**
     * Streaming call. The fake computes the full answer first, then emits it word by word, which is
     * what a client of a real streaming API observes: several small chunks, usage on the last one.
     * A tool-call response is emitted as a single chunk (tool calls are never split here).
     *
     * @param prompt messages plus (optional) options
     * @return a finite stream of partial responses
     */
    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        ChatResponse full = call(prompt);
        if (full.hasToolCalls()) {
            // The ToolCallingAdvisor's streaming path aggregates chunks and then runs the tools.
            return Flux.just(full);
        }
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
     * The model's options (2.0 name; {@code getDefaultOptions()} is deprecated for removal).
     * Options are immutable in 2.x, so the instance can be shared: callers change a copy with
     * {@code mutate()}.
     *
     * @return the options (model name and temperature 0)
     */
    @Override
    public ChatOptions getOptions() {
        return options;
    }

    /**
     * Number of times the model generated an answer (each tool round counts once).
     *
     * @return invocation count since start-up
     */
    public int callCount() {
        return calls.get();
    }

    /** Asks the rules for an answer and wraps it into a ChatResponse with metadata. */
    private ChatResponse generate(Prompt prompt) {
        calls.incrementAndGet();
        // Tool definitions are what the model would receive as a JSON "tools" array.
        List<ToolDefinition> tools = prompt.getOptions() instanceof ToolCallingChatOptions tco
                ? toolCallingManager.resolveToolDefinitions(tco)
                : List.of();
        FakeRequest request = new FakeRequest(prompt, tools);
        AssistantMessage answer = rules.stream()
                .map(rule -> rule.reply(request))
                .flatMap(Optional::stream)
                .findFirst()
                .orElseGet(() -> new AssistantMessage("I have no answer for that."));

        // Finish reason as OpenAI would report it: TOOL_CALLS when the model wants tools.
        String finishReason = answer.hasToolCalls() ? "TOOL_CALLS" : "STOP";
        Generation generation = new Generation(answer,
                ChatGenerationMetadata.builder().finishReason(finishReason).build());

        // "Tokens" are words here: input = every message of the prompt, output = the answer.
        // Usage is per call; in 2.x the ToolCallingAdvisor adds the rounds of a tool loop together.
        int promptTokens = prompt.getInstructions().stream().map(Message::getText).mapToInt(Words::count).sum();
        int completionTokens = answer.hasToolCalls()
                ? answer.getToolCalls().stream().mapToInt(tc -> Words.count(tc.arguments())).sum()
                : Words.count(answer.getText());

        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .id("fake-" + calls.get())
                .model(MODEL_NAME)
                .usage(new DefaultUsage(promptTokens, completionTokens))
                .build();
        return new ChatResponse(List.of(generation), metadata);
    }
}
