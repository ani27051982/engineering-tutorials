package com.tutorials.springai1.tools;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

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
 * which (5) writes the final answer. In Spring AI 1.x steps 3-4 happen <b>inside the ChatModel</b>
 * (internal tool execution); you can switch that off and drive the loop yourself, shown in
 * {@link #userControlledLoop}.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class ToolCallingService {

    /** The most tool rounds {@link #userControlledLoop} runs for one question. */
    static final int MAX_TOOL_ROUNDS = 10;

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
                // tools(Object...) scans the objects for @Tool methods.
                .tools(libraryTools)
                // toolCallbacks(...) adds ready-made callbacks such as FunctionToolCallback.
                .toolCallbacks(LateFeeCalculator.toolCallback())
                // Visible to tools, invisible to the model.
                .toolContext(Map.of(LibraryTools.MEMBER_ID, memberId))
                .call()
                .content();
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
     * User-controlled tool execution (Spring AI 1.x): disable the model's internal loop, inspect
     * each tool call, run it with the ToolCallingManager, and send the result back yourself.
     * Useful for auditing, asking a human for approval, or running tools elsewhere.
     *
     * @param question the user's question
     * @param memberId the signed-in member, passed to tools through the tool context
     * @return what happened, step by step
     * @throws IllegalStateException when the model still asks for tools after {@link #MAX_TOOL_ROUNDS} rounds
     */
    public LoopTrace userControlledLoop(String question, String memberId) {
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(allTools())
                .toolContext(Map.of(LibraryTools.MEMBER_ID, memberId))
                // The 1.x switch; removed in 2.0, where the loop lives in ToolCallingAdvisor instead.
                .internalToolExecutionEnabled(false)
                .build();
        Prompt prompt = new Prompt(List.of(new UserMessage(question)), options);
        List<String> steps = new ArrayList<>();

        ChatResponse response = chatModel.call(prompt);
        int rounds = 0;
        while (response.hasToolCalls()) {
            if (++rounds > MAX_TOOL_ROUNDS) {
                // Whoever drives the loop also has to end it: a model may ask for tools forever.
                throw new IllegalStateException("the model still asks for tools after " + MAX_TOOL_ROUNDS + " rounds");
            }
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
