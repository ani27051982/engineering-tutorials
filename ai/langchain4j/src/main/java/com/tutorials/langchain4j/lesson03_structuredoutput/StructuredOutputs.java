package com.tutorials.langchain4j.lesson03_structuredoutput;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.fakes.Rules;

import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.service.AiServices;

/**
 * Lesson 03: an offline "extraction model" plus the service factory.
 *
 * <p>The fake extracts with regular expressions (that is the stand-in for the LLM) and then
 * answers in whatever shape the request asks for: JSON when a schema or JSON instructions are
 * present, one item per line for {@code List<String>}, a bare enum name for enums.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class StructuredOutputs {

    /** Sample email used by the demo and the tests. */
    public static final String EMAIL = """
            From: Ana Lima <ana.lima@example.com>
            Subject: Wrong helmet size, need it before Saturday's race!
            Hi, order A-1001 arrived but the helmet is size S, I ordered M.
            Order lines:
            1 x Aero Helmet @ 89.90
            2 x Bottle Cage @ 12.50
            Please fix this before Saturday, thanks.
            """;

    private static final Pattern FROM = Pattern.compile("From: (.+?) <(.+?)>");
    private static final Pattern LINE = Pattern.compile("(\\d+) x (.+?) @ (\\d+\\.\\d+)");

    private StructuredOutputs() {
    }

    /** @param jsonSchemaCapable whether the fake declares RESPONSE_FORMAT_JSON_SCHEMA */
    public static FakeChatModel model(boolean jsonSchemaCapable) {
        return FakeChatModel.builder()
                .supportsJsonSchema(jsonSchemaCapable)
                .rule(Rules.when(r -> asked(r, "extract a support ticket"), r -> ticketJson(email(r))))
                .rule(Rules.when(r -> asked(r, "extract the line items"), r -> "{\"values\": " + itemsJson(email(r)) + "}"))
                .rule(Rules.when(r -> asked(r, "classify this email"), r -> category(email(r))))
                .rule(Rules.when(r -> asked(r, "is this email urgent"), r -> String.valueOf(urgent(email(r)))))
                .rule(Rules.when(r -> asked(r, "list the products"), StructuredOutputs::products))
                .build();
    }

    public static TicketExtractor extractor(FakeChatModel model) {
        return AiServices.create(TicketExtractor.class, model);
    }

    private static boolean asked(ChatRequest request, String phrase) {
        return Requests.lastUserLower(request).contains(phrase);
    }

    /** The email part of the prompt: everything after the first colon of the instruction line. */
    private static String email(ChatRequest request) {
        String text = Requests.lastUserText(request);
        return text.substring(text.indexOf(':') + 1);
    }

    static String category(String email) {
        String lower = email.toLowerCase(Locale.ROOT);
        if (lower.contains("order")) {
            return "ORDER";
        }
        if (lower.contains("broken") || lower.contains("repair")) {
            return "REPAIR";
        }
        if (lower.contains("refund") || lower.contains("invoice")) {
            return "BILLING";
        }
        return "OTHER";
    }

    static boolean urgent(String email) {
        String lower = email.toLowerCase(Locale.ROOT);
        return lower.contains("before") || lower.contains("urgent") || lower.contains("asap");
    }

    private static List<String[]> lines(String email) {
        List<String[]> lines = new ArrayList<>();
        Matcher m = LINE.matcher(email);
        while (m.find()) {
            lines.add(new String[] {m.group(1), m.group(2).trim(), m.group(3)});
        }
        return lines;
    }

    private static String itemsJson(String email) {
        return lines(email).stream()
                .map(l -> "{\"product\": \"" + l[1] + "\", \"quantity\": " + l[0] + ", \"unitPrice\": " + l[2] + "}")
                .collect(Collectors.joining(", ", "[", "]"));
    }

    private static String ticketJson(String email) {
        Matcher from = FROM.matcher(email);
        boolean found = from.find();
        String name = found ? from.group(1) : "unknown";
        String address = found ? from.group(2) : "unknown";
        String priority = urgent(email) ? "HIGH" : "MEDIUM";
        return """
                {"customer": {"name": "%s", "email": "%s"},
                 "category": "%s", "priority": "%s",
                 "items": %s,
                 "summary": "Wrong helmet size delivered for order A-1001, needed before Saturday."}"""
                .formatted(name, address, category(email), priority, itemsJson(email));
    }

    /** {@code List<String>}: JSON {"values": [...]} when a schema was requested, else one per line. */
    private static String products(ChatRequest request) {
        List<String> names = lines(email(request)).stream().map(l -> l[1]).toList();
        if (request.responseFormat() != null && request.responseFormat().jsonSchema() != null) {
            return names.stream().map(n -> "\"" + n + "\"").collect(Collectors.joining(", ", "{\"values\": [", "]}"));
        }
        return String.join("\n", names);
    }
}
