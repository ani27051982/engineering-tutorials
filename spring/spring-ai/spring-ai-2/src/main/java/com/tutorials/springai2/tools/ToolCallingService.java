package com.tutorials.springai2.tools;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.client.AdvisorParams;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

/**
 * Tool calling (a.k.a. function calling): letting the model ask the application for facts or actions.
 *
 * <p>The round trip: (1) the request carries tool definitions; (2) the model answers with a tool
 * call instead of text; (3) the framework runs the tool; (4) the result goes back to the model,
 * which (5) writes the final answer.
 *
 * <p><b>What changed in Spring AI 2.0.</b> In 1.x steps 3-4 happened inside every {@code ChatModel}
 * ("internal tool execution", switched off with {@code internalToolExecutionEnabled(false)}). In 2.x
 * the model only answers with tool calls and the loop lives in the {@code ToolCallingAdvisor}, which
 * {@code ChatClient} registers automatically. Three consequences are shown here:
 * <ul>
 *   <li>{@link #ask}: {@code tools(Object...)} now takes {@code @Tool} objects <i>and</i> ready-made
 *       {@code ToolCallback}s (the separate {@code toolCallbacks(...)} is deprecated);</li>
 *   <li>{@link #toolCallsOnly}: switch the auto-registered advisor off for one request with
 *       {@code AdvisorParams.toolCallingAdvisorAutoRegister(false)} and you get the raw tool call;</li>
 *   <li>{@link #userControlledLoop}: with the {@code ChatModel} directly, no flag is needed any more:
 *       the model never runs tools, you drive the loop with the {@code ToolCallingManager}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class ToolCallingService {

    private final ChatClient chatClient;

    private final ChatModel chatModel;

    private final LibraryTools libraryTools;

    private final ToolCallingManager toolCallingManager;

    /**
     * Creates the service.
     *
     * @param builder            ChatClient builder
     * @param chatModel          the model, for the user-controlled loop
     * @param libraryTools       the @Tool methods
     * @param toolCallingManager auto-configured manager that executes tool calls
     */
    public ToolCallingService(ChatClient.Builder builder, ChatModel chatModel, LibraryTools libraryTools,
                              ToolCallingManager toolCallingManager) {
        this.chatClient = builder.build();
        this.chatModel = chatModel;
        this.libraryTools = libraryTools;
        this.toolCallingManager = toolCallingManager;
    }

    /**
     * Asks a question with all library tools available.
     *
     * @param question the user's question
     * @param memberId the signed-in member, passed to tools through the tool context
     * @return the final answer (or the direct result of a returnDirect tool)
     */
    public String ask(String question, String memberId) {
        return chatClient.prompt()
                .user(question)
                // 2.x: one varargs method for everything: @Tool objects (scanned for @Tool methods)
                // and ready-made ToolCallbacks such as this FunctionToolCallback. In 1.x the callback
                // went through toolCallbacks(...), which still compiles in 2.x but is deprecated.
                .tools(libraryTools, LateFeeCalculator.toolCallback())
                // Visible to tools, invisible to the model.
                .toolContext(Map.of(LibraryTools.MEMBER_ID, memberId))
                .call()
                .content();
    }

    /**
     * Asks with tools but WITHOUT the auto-registered ToolCallingAdvisor: the response is the
     * model's raw tool-call request, nothing is executed. Handy to test which tool a prompt selects,
     * or to hand tool calls to another system.
     *
     * @param question the user's question
     * @return the tool calls the model asked for (empty when it answered directly)
     */
    public List<AssistantMessage.ToolCall> toolCallsOnly(String question) {
        ChatResponse response = chatClient.prompt()
                .user(question)
                .tools(libraryTools, LateFeeCalculator.toolCallback())
                // New in 2.0: per-request opt-out of the ToolCallingAdvisor. Globally the same is
                // spring.ai.chat.client.tool-calling.enabled=false.
                .advisors(AdvisorParams.toolCallingAdvisorAutoRegister(false))
                .call()
                .chatResponse();
        return response == null || response.getResult() == null
                ? List.of()
                : response.getResult().getOutput().getToolCalls();
    }

    /**
     * The same question without tools: the model cannot look anything up.
     *
     * @param question the user's question
     * @return the answer without tool support
     */
    public String askWithoutTools(String question) {
        return chatClient.prompt().user(question).call().content();
    }

    /**
     * Names of the tools the model is offered, as derived from the annotations and the function.
     *
     * @return tool names in declaration order
     */
    public List<String> toolNames() {
        List<String> names = new ArrayList<>();
        for (ToolCallback callback : allTools()) {
            names.add(callback.getToolDefinition().name());
        }
        return names;
    }

    /**
     * The JSON schema the model receives for one tool's parameters.
     *
     * @param name tool name
     * @return the input schema
     */
    public String inputSchema(String name) {
        return allTools().stream()
                .filter(t -> t.getToolDefinition().name().equals(name))
                .findFirst()
                .orElseThrow()
                .getToolDefinition()
                .inputSchema();
    }

    /**
     * User-controlled tool execution with the {@code ChatModel} directly: inspect each tool call,
     * run it with the ToolCallingManager, and send the result back yourself. Useful for auditing,
     * asking a human for approval, or running tools elsewhere. In 1.x this needed
     * {@code internalToolExecutionEnabled(false)}; in 2.x it is simply how a ChatModel behaves.
     *
     * <p>Whoever drives the loop also has to end it: a model may ask for tools forever. In 2.1 the
     * ToolCallingManager counts the calls and gives up ({@code spring.ai.tools.limits.*}, 40 calls per
     * tool and 150 in total by default).
     *
     * @param question the user's question
     * @param memberId the signed-in member, passed to tools through the tool context
     * @return what happened, step by step
     * @throws org.springframework.ai.model.tool.ToolCallLimitExceededException when the model does not stop
     */
    public LoopTrace userControlledLoop(String question, String memberId) {
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(allTools())
                .toolContext(Map.of(LibraryTools.MEMBER_ID, memberId))
                // No internalToolExecutionEnabled(false) here: the flag was removed in 2.0 because no
                // ChatModel runs tools by itself any more. Options are immutable: build them once.
                .model(chatModel.getOptions().getModel())
                .build();
        Prompt prompt = new Prompt(List.of(new UserMessage(question)), options);
        List<String> steps = new ArrayList<>();

        ChatResponse response = chatModel.call(prompt);
        // hasToolCalls() is the 2.x eligibility check (ToolExecutionEligibilityChecker's default).
        while (response.hasToolCalls()) {
            for (AssistantMessage.ToolCall call : response.getResult().getOutput().getToolCalls()) {
                steps.add("model asked for " + call.name() + " " + call.arguments());
            }
            // Runs the tools and returns the conversation extended by the tool results.
            ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, response);
            steps.add("tools answered, conversation has " + result.conversationHistory().size() + " messages");
            if (result.returnDirect()) {
                // @Tool(returnDirect = true): the tool's answer is the final answer, no second model turn.
                return new LoopTrace(steps, ToolExecutionResult.buildGenerations(result).get(0).getOutput().getText());
            }
            prompt = new Prompt(result.conversationHistory(), options);
            response = chatModel.call(prompt);
        }
        return new LoopTrace(steps, response.getResult().getOutput().getText());
    }

    /**
     * Trace of a user-controlled tool loop.
     *
     * @param steps  what happened, one line per step
     * @param answer the final answer
     */
    public record LoopTrace(List<String> steps, String answer) {
    }

    private List<ToolCallback> allTools() {
        List<ToolCallback> tools = new ArrayList<>(Arrays.asList(ToolCallbacks.from(libraryTools)));
        tools.add(LateFeeCalculator.toolCallback());
        return tools;
    }
}
