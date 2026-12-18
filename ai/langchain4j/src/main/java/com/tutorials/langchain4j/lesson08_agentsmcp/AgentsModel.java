package com.tutorials.langchain4j.lesson08_agentsmcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.fakes.Rule;
import com.tutorials.langchain4j.fakes.Rules;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.request.ChatRequest;

/**
 * STAND-IN model for lesson 08. It plays three roles, chosen by the prompt it receives:
 * the writer and editor agents, the supervisor's planner, and an assistant that calls MCP tools.
 * The planner role answers with the JSON {@code AgentInvocation} the supervisor expects:
 * {@code {"agentName": "...", "arguments": {...}}}, and {@code "done"} to finish.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class AgentsModel {

    /** First words of the supervisor's built-in planner system prompt. */
    static final String PLANNER_MARKER = "You are a planner expert";

    private static final Pattern WRITE = Pattern.compile("Write a one sentence blurb for (.+) that costs (.+)\\.");
    private static final Pattern MEET = Pattern.compile("Meet the (.+?):.*yours for (.+)\\.");
    private static final Pattern FACTS = Pattern.compile("using only these facts: (.*)", Pattern.DOTALL);
    private static final Pattern REQUEST = Pattern.compile("The user request is: '(.*?)'\\.\\s", Pattern.DOTALL);
    private static final Pattern LAST = Pattern.compile("The last received response is: '(.*?)'\\.\\s",
            Pattern.DOTALL);
    private static final Pattern ORDER_ID = Pattern.compile("A-\\d{4}");
    private static final Pattern IN_CURRENCY = Pattern.compile("\\bin (EUR|GBP|USD)\\b");
    private static final Pattern TOTAL = Pattern.compile("total ([0-9.]+) ([A-Z]{3})");
    private static final Pattern SKU = Pattern.compile("\\b([A-Z]+-[A-Z0-9]+)\\b");
    private static final Pattern COUNTRY = Pattern.compile("\\bto ([A-Z][a-z]+)\\b");

    private AgentsModel() {
    }

    /** One model for every role of the lesson. */
    public static FakeChatModel model() {
        return FakeChatModel.builder()
                .rule(planner(false))
                .rule(writer())
                .rule(editor())
                .rule(replyWriter())
                .rule(Rules.callTool("stock_level",
                        r -> Requests.lastUserLower(r).contains("stock"),
                        r -> "{\"sku\":\"" + sku(Requests.lastUserText(r)) + "\"}"))
                .rule(Rules.callTool("shipping_quote",
                        r -> Requests.lastUserLower(r).contains("ship"),
                        r -> "{\"country\":\"" + country(Requests.lastUserText(r)) + "\",\"weightKg\":2}"))
                .rule(Rules.afterTools(results -> "The shop system says: " + results.get(0).text()))
                .build();
    }

    /** A broken planner that never says "done": it keeps calling the order lookup. */
    public static FakeChatModel runawayPlanner() {
        return FakeChatModel.builder().rule(planner(true)).rule(replyWriter()).build();
    }

    private static Rule writer() {
        return Rules.when(r -> WRITE.matcher(Requests.lastUserText(r)).find(), r -> {
            Matcher m = WRITE.matcher(Requests.lastUserText(r));
            m.find();
            return "Meet the " + m.group(1) + ": light, safe and comfortable on every ride, yours for "
                    + m.group(2) + ".";
        });
    }

    private static Rule editor() {
        return Rules.when(r -> Requests.lastUserText(r).startsWith("Shorten this blurb"), r -> {
            Matcher m = MEET.matcher(Requests.lastUserText(r));
            return m.find() ? "The " + m.group(1) + ", only " + m.group(2) + "!" : "Ride more!";
        });
    }

    private static Rule replyWriter() {
        return Rules.when(r -> FACTS.matcher(Requests.lastUserText(r)).find(), r -> {
            Matcher m = FACTS.matcher(Requests.lastUserText(r));
            m.find();
            return "Hi! " + m.group(1).strip() + " Thanks for riding with Spoke & Chain.";
        });
    }

    /**
     * The planner. It reads the request and every response it was shown so far (the supervisor
     * keeps the planner's conversation in chat memory) and decides the next step.
     */
    private static Rule planner(boolean runaway) {
        return request -> {
            if (!Requests.systemText(request).startsWith(PLANNER_MARKER)) {
                return Optional.empty();
            }
            String user = Requests.lastUserText(request);
            String ask = group(REQUEST, user);
            String orderId = group(ORDER_ID, ask, 0);
            if (runaway) {
                return json("orderLookup", "{\"orderId\":\"" + orderId + "\"}");
            }
            List<String> seen = new ArrayList<>();
            for (String text : Requests.userTexts(request)) {
                String last = group(LAST, text);
                if (!last.isBlank() && !last.startsWith("agent '")) {
                    seen.add(last);
                }
            }
            String latest = seen.isEmpty() ? "" : seen.get(seen.size() - 1);
            String currency = group(IN_CURRENCY, ask);
            if (seen.isEmpty()) {
                return json("orderLookup", "{\"orderId\":\"" + orderId + "\"}");
            }
            if (latest.startsWith("Order ") && !currency.isEmpty()) {
                Matcher total = TOTAL.matcher(latest);
                total.find();
                return json("currencyConverter", "{\"amount\":\"" + total.group(1) + "\",\"from\":\""
                        + total.group(2) + "\",\"to\":\"" + currency + "\"}");
            }
            if (!latest.startsWith("Hi!")) {
                return json("replyWriter", "{\"facts\":\"" + String.join(" ", seen) + "\"}");
            }
            return json("done", "{\"response\":\"Looked up the order and wrote a reply.\"}");
        };
    }

    private static Optional<AiMessage> json(String agentName, String arguments) {
        return Optional.of(AiMessage.from("{\"agentName\":\"" + agentName + "\",\"arguments\":" + arguments + "}"));
    }

    private static String group(Pattern pattern, String text) {
        return group(pattern, text, 1);
    }

    private static String group(Pattern pattern, String text, int group) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(group) : "";
    }

    static String sku(String text) {
        String found = group(SKU, text);
        return found.isEmpty() ? "UNKNOWN" : found;
    }

    static String country(String text) {
        String found = group(COUNTRY, text);
        return found.isEmpty() ? "Germany" : found.toUpperCase(Locale.ROOT).charAt(0) + found.substring(1);
    }
}
