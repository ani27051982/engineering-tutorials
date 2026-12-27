package com.tutorials.langchain4j.lesson04_tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.fakes.Rule;
import com.tutorials.langchain4j.fakes.Rules;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.tool.ToolErrorHandlerResult;

/**
 * Lesson 04: tool calling with AI services, and an offline model that calls tools.
 *
 * <p>The loop, which AiServices runs for you: send messages plus tool specifications; if the reply
 * holds tool calls, execute them, append one {@code ToolExecutionResultMessage} per call and call
 * the model again; stop at the first reply without tool calls. Each model reply with tool calls is
 * one "round trip"; {@code maxToolCallingRoundTrips} (default 100) bounds the loop.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class ToolsBasics {

    /** The service the lesson builds. */
    public interface ShopAgent {
        String chat(String message);

        Result<String> chatWithResult(String message);
    }

    private static final System.Logger LOG = System.getLogger(ToolsBasics.class.getName());
    private static final Pattern ORDER_ID = Pattern.compile("[A-Z]-\\d{4}");
    private static final Pattern MONEY = Pattern.compile("(\\d+(?:\\.\\d+)?) ([A-Z]{3}) to ([A-Z]{3})");
    private static final Pattern TOTAL = Pattern.compile("total (\\d+\\.\\d+) ([A-Z]{3})");

    private ToolsBasics() {
    }

    /** The offline model; its rules mirror what a capable LLM would do with these tools. */
    public static FakeChatModel model() {
        return FakeChatModel.builder()
                .rule(hallucinatedTool())
                .rule(Rules.callTool("orderStatus", r -> Requests.lastUserLower(r).contains("broken arguments"),
                        r -> "{\"orderId\": "))  // truncated JSON, as a model sometimes produces
                .rule(Rules.callTool("bookRepair", r -> Requests.lastUserLower(r).contains("book a repair"),
                        r -> "{\"problem\": \"squeaky brakes\"}"))
                .rule(statusOfEveryOrder())
                .rule(convertAfterStatus())
                .rule(Rules.callTool("convert", r -> MONEY.matcher(Requests.lastUserText(r)).find(), ToolsBasics::convertArgs))
                .rule(Rules.afterTools(ToolsBasics::summarise))
                .build();
    }

    /** Default service: errors thrown by tools are sent to the model as text (1.x default, sync mode). */
    public static ShopAgent agent(FakeChatModel model, ShopTools tools) {
        return AiServices.builder(ShopAgent.class)
                .chatModel(model)
                .tools(tools)
                .build();
    }

    /**
     * Production-style service: a bounded loop, a sanitised tool-error message (the raw exception
     * text leaks table names here) and explicit strategies for hallucinated names and bad arguments.
     */
    public static ShopAgent hardenedAgent(FakeChatModel model, ShopTools tools, int maxRoundTrips) {
        return AiServices.builder(ShopAgent.class)
                .chatModel(model)
                .tools(tools)
                .maxToolCallingRoundTrips(maxRoundTrips)
                .toolExecutionErrorHandler((error, context) -> {
                    String tool = context.toolExecutionRequest().name();
                    // The model gets a safe text, the operator gets the real reason.
                    LOG.log(System.Logger.Level.WARNING, "tool {0} failed: {1}", tool, error);
                    return ToolErrorHandlerResult.text("Tool " + tool + " failed: " + (error instanceof IllegalArgumentException
                            && tool.equals("orderStatus") ? "the order was not found." : "it could not handle these arguments."));
                })
                .toolArgumentsErrorHandler((error, context) -> ToolErrorHandlerResult.text(
                        "Invalid arguments for " + context.toolExecutionRequest().name() + ", send valid JSON."))
                .hallucinatedToolNameStrategy(request -> ToolExecutionResultMessage.from(
                        request, "There is no tool called " + request.name() + "."))
                .build();
    }

    // ---- rules of the fake model -------------------------------------------------------------

    /** Several order ids in one question: several tool calls in ONE reply (parallel tool calling). */
    private static Rule statusOfEveryOrder() {
        return request -> {
            if (!Requests.offersTool(request, "orderStatus") || !Requests.isFreshTurn(request)) {
                return Optional.empty();
            }
            List<String> ids = orderIds(Requests.lastUserText(request));
            if (ids.isEmpty()) {
                return Optional.empty();
            }
            List<ToolExecutionRequest> calls = new ArrayList<>();
            for (int i = 0; i < ids.size(); i++) {
                calls.add(Rules.toolCall(request, "orderStatus", "{\"orderId\": \"" + ids.get(i) + "\"}", i));
            }
            return Optional.of(AiMessage.from(calls));
        };
    }

    /** "Convert the total of order X to EUR": a second, dependent round (sequential tool calling). */
    private static Rule convertAfterStatus() {
        return request -> {
            List<ToolExecutionResultMessage> results = Requests.latestToolResults(request);
            String question = Requests.lastUserText(request);
            if (results.size() != 1 || !"orderStatus".equals(results.get(0).toolName())
                    || !question.toLowerCase(Locale.ROOT).contains("convert") || !Requests.offersTool(request, "convert")) {
                return Optional.empty();
            }
            Matcher total = TOTAL.matcher(results.get(0).text());
            Matcher target = Pattern.compile("to ([A-Z]{3})").matcher(question);
            if (!total.find() || !target.find()) {
                return Optional.empty();
            }
            String args = "{\"amount\": %s, \"from\": \"%s\", \"to\": \"%s\"}".formatted(total.group(1), total.group(2), target.group(1));
            return Optional.of(AiMessage.from(Rules.toolCall(request, "convert", args, 0)));
        };
    }

    /** The model invents a tool that was never offered. */
    private static Rule hallucinatedTool() {
        return request -> Requests.isFreshTurn(request) && Requests.lastUserLower(request).contains("teleport")
                ? Optional.of(AiMessage.from(Rules.toolCall(request, "teleportBike", "{}", 0)))
                : Optional.empty();
    }

    private static String convertArgs(ChatRequest request) {
        Matcher m = MONEY.matcher(Requests.lastUserText(request));
        m.find();
        return "{\"amount\": %s, \"from\": \"%s\", \"to\": \"%s\"}".formatted(m.group(1), m.group(2), m.group(3));
    }

    private static List<String> orderIds(String text) {
        List<String> ids = new ArrayList<>();
        Matcher m = ORDER_ID.matcher(text);
        while (m.find()) {
            ids.add(m.group());
        }
        return ids;
    }

    /** Final answer built from the tool results; failed tools are reported, not hidden. */
    private static String summarise(List<ToolExecutionResultMessage> results) {
        return results.stream()
                .map(r -> Boolean.TRUE.equals(r.isError()) || r.text().startsWith("Invalid") || r.text().startsWith("There is no")
                        || r.text().contains("failed") || r.text().startsWith("No order")
                        ? "Sorry, I could not do that (" + r.text() + ")"
                        : "convert".equals(r.toolName()) ? "That is " + r.text() + "." : "Your " + r.text() + ".")
                .collect(Collectors.joining(" "));
    }
}
