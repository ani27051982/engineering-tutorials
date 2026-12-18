package com.tutorials.mcp.lesson06_mcpwithagent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;

import com.tutorials.mcp.lesson06_mcpwithagent.AgentModel.FinalAnswer;
import com.tutorials.mcp.lesson06_mcpwithagent.AgentModel.Message;
import com.tutorials.mcp.lesson06_mcpwithagent.AgentModel.Role;
import com.tutorials.mcp.lesson06_mcpwithagent.AgentModel.ToolCall;
import com.tutorials.mcp.lesson06_mcpwithagent.AgentModel.ToolSpec;
import com.tutorials.mcp.lesson06_mcpwithagent.AgentModel.Turn;

/**
 * Lesson 06: a minimal agent loop whose tools live behind MCP.
 *
 * <pre>
 *   conversation = [system, user]
 *   repeat up to maxSteps:
 *       turn = model.next(conversation, tools)
 *       FinalAnswer      -> done
 *       ToolCall         -> approval check -> MCP tools/call -> append the result -> loop
 *   out of steps     -> stop with a clear message (never loop forever, never bill forever)
 * </pre>
 *
 * <p>Production concerns shown here: a hard step budget, a human-approval hook for tools that are not
 * read-only, and a trace of every step for debugging and evaluation.
 *
 * @author Animesh Kumar Dubey
 */
public final class AgentLoop {

    /**
     * Outcome of one run.
     *
     * @param answer    final text for the user
     * @param trace     one line per step
     * @param toolCalls how many tools were called
     * @param stopped   {@code true} if the step budget ran out
     */
    public record Result(String answer, List<String> trace, int toolCalls, boolean stopped) {
    }

    /** System prompt; real hosts add the MCP server's {@code instructions} here. */
    public static final String SYSTEM = "You are a library assistant. Use the tools; never invent book ids.";

    private final AgentModel model;

    private final McpToolBridge tools;

    private final int maxSteps;

    private final BiPredicate<ToolSpec, ToolCall> approval;

    /**
     * Creates the loop.
     *
     * @param model    the model (a stand-in in tests)
     * @param tools    MCP tools, bridged
     * @param maxSteps maximum number of model turns
     * @param approval decides whether a tool call may run; called for every call
     */
    public AgentLoop(AgentModel model, McpToolBridge tools, int maxSteps, BiPredicate<ToolSpec, ToolCall> approval) {
        this.model = model;
        this.tools = tools;
        this.maxSteps = maxSteps;
        this.approval = approval;
    }

    /**
     * The default policy: read-only tools run, anything else needs a human (here: denied).
     *
     * @return the policy
     */
    public static BiPredicate<ToolSpec, ToolCall> readOnlyOnly() {
        return (spec, call) -> spec != null && spec.readOnly();
    }

    /**
     * Runs one task.
     *
     * @param userMessage what the user asked
     * @return the result
     */
    public Result run(String userMessage) {
        List<ToolSpec> specs = tools.specs();
        List<Message> conversation = new ArrayList<>(List.of(Message.of(Role.SYSTEM, SYSTEM),
                Message.of(Role.USER, userMessage)));
        List<String> trace = new ArrayList<>();
        int calls = 0;
        for (int step = 1; step <= maxSteps; step++) {
            Turn turn = model.next(List.copyOf(conversation), specs);
            if (turn instanceof FinalAnswer answer) {
                trace.add(step + ". answer: " + answer.text());
                return new Result(answer.text(), trace, calls, false);
            }
            ToolCall call = (ToolCall) turn;
            // Sorted rendering: argument maps have no defined order, traces must be reproducible.
            String args = String.valueOf(new java.util.TreeMap<>(call.arguments()));
            conversation.add(new Message(Role.ASSISTANT, "call " + call.name() + " " + args, call.name()));
            ToolSpec spec = specs.stream().filter(s -> s.name().equals(call.name())).findFirst().orElse(null);
            String result;
            if (spec != null && !approval.test(spec, call)) {
                result = "ERROR: the user did not approve " + call.name();
            } else {
                result = tools.execute(call);
                calls++;
            }
            trace.add(step + ". " + call.name() + " " + args + " -> " + result.replace("\n", " / "));
            conversation.add(new Message(Role.TOOL, result, call.name()));
        }
        trace.add("stopped: step budget of " + maxSteps + " exhausted");
        return new Result("Sorry, I could not finish that within " + maxSteps + " steps.", trace, calls, true);
    }
}
