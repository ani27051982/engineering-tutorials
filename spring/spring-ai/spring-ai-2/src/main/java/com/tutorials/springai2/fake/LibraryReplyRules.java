package com.tutorials.springai2.fake;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

// Jackson 3: new Maven group (tools.jackson) and new packages (tools.jackson.*). Spring AI 2.x and
// Spring Boot 4 use Jackson 3; only the annotations (com.fasterxml.jackson.annotation) kept their package.
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;

import com.tutorials.springai2.catalog.Book;
import com.tutorials.springai2.catalog.BookCatalog;

/**
 * The "knowledge" of the fake chat model: deterministic rules for the library assistant domain.
 *
 * <p>Each rule recognises one kind of prompt that Spring AI itself (or this app) produces and
 * answers the way a well-behaved LLM would. Reading the rules is a good way to learn what
 * Spring AI really sends to a model:
 * <ul>
 *   <li>evaluators ask "Answer YES ... or NO" and "Respond with yes ... or no";</li>
 *   <li>{@code KeywordMetadataEnricher} asks for "unique keywords for this document";</li>
 *   <li>structured output appends a JSON schema or "comma-separated values" instructions;</li>
 *   <li>RAG advisors wrap retrieved documents into a "Context information is below" block;</li>
 *   <li>tool calling sends tool definitions and later a tool response message.</li>
 * </ul>
 * Rules are ordered from most to least specific; {@link #all()} ends with a catch-all.
 *
 * @author Animesh Kumar Dubey
 */
public class LibraryReplyRules {

    /** Jackson 3 mappers are immutable and thread-safe; build once with the builder (no setters any more). */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** "You are a friendly librarian." becomes the persona "friendly librarian". */
    private static final Pattern PERSONA = Pattern.compile("You are (?:a |an |the )?([^.\\n]+)\\.");

    private static final Pattern MY_NAME_IS = Pattern.compile("(?i)my name is ([\\p{L}]+)");

    /** The separator Spring AI's RAG templates put around the retrieved context. */
    private static final String DASHES = "---------------------";

    /** "books by Tolkien do you have?" -> "Tolkien": the name ends at a verb, punctuation or the end. */
    private static final Pattern BOOKS_BY =
            Pattern.compile("(?i)books by ([\\p{L}.' -]+?)(?:\\s+(?:do|does|are|have|in|on)\\b|[?.!,]|$)");

    /** At most nine digits, so the number always fits an int. */
    private static final Pattern NUMBER = Pattern.compile("\\b(\\d{1,9})\\b");

    private final BookCatalog catalog;

    /**
     * Creates the rules.
     *
     * @param catalog the book catalogue the "model" knows about
     */
    public LibraryReplyRules(BookCatalog catalog) {
        this.catalog = catalog;
    }

    /**
     * All rules in the order the fake model should try them.
     *
     * @return ordered rules, the last one always answers
     */
    public List<ReplyRule> all() {
        return List.of(this::relevancyGrader, this::factChecker, this::keywordExtractor, this::jsonSchemaOutput,
                this::listOutput, this::mapOutput, this::emptyContextRefusal, this::answerFromContext,
                this::toolResultSummary, this::toolCaller, this::memory, this::greeting, this::recommendation,
                this::fallback);
    }

    // ---------------------------------------------------------------- evaluation

    /** RelevancyEvaluator: YES when every content word of the response occurs in the context. */
    Optional<AssistantMessage> relevancyGrader(FakeRequest request) {
        String text = request.userText();
        if (!text.contains("Answer YES, if the response")) {
            return Optional.empty();
        }
        String response = between(text, "Response:", "Context:");
        String context = between(text, "Context:", "Answer:");
        return ReplyRule.text(supported(response, context) ? "YES" : "NO");
    }

    /** FactCheckingEvaluator: "yes" when every content word of the claim occurs in the document. */
    Optional<AssistantMessage> factChecker(FakeRequest request) {
        String text = request.userText();
        if (!text.contains("Claim:") || !text.contains("Document:")) {
            return Optional.empty();
        }
        String document = between(text, "Document:", "Claim:");
        String claim = text.substring(text.indexOf("Claim:") + "Claim:".length());
        return ReplyRule.text(supported(claim, document) ? "yes" : "no");
    }

    /** True when the evidence contains every content word of the statement (a strict "grounded" check). */
    static boolean supported(String statement, String evidence) {
        List<String> claimWords = Words.contentWords(statement);
        List<String> evidenceWords = Words.contentWords(evidence);
        return !claimWords.isEmpty() && evidenceWords.containsAll(claimWords);
    }

    // ---------------------------------------------------------------- ETL

    /** KeywordMetadataEnricher: the N most frequent content words of the document. */
    Optional<AssistantMessage> keywordExtractor(FakeRequest request) {
        String text = request.userText();
        int marker = text.indexOf("unique keywords for this");
        if (marker < 0) {
            return Optional.empty();
        }
        Matcher count = Pattern.compile("Give (\\d+) unique keywords").matcher(text);
        int n = count.find() ? Integer.parseInt(count.group(1)) : 3;
        String document = text.substring(0, text.lastIndexOf("Give", marker));
        // Frequency first, then first appearance: a stable, explainable ranking.
        Map<String, Integer> freq = new LinkedHashMap<>();
        for (String w : Words.contentWords(document)) {
            if (w.length() > 2 && !w.chars().allMatch(Character::isDigit)) {
                freq.merge(w, 1, Integer::sum);
            }
        }
        String keywords = freq.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(n)
                .map(Map.Entry::getKey)
                .collect(Collectors.joining(", "));
        return ReplyRule.text(keywords);
    }

    // ---------------------------------------------------------------- structured output

    /** BeanOutputConverter: read the JSON schema appended to the prompt and fill it from the catalogue. */
    Optional<AssistantMessage> jsonSchemaOutput(FakeRequest request) {
        String text = request.userText();
        if (!text.contains("JSON Schema instance")) {
            return Optional.empty();
        }
        // The schema sits between ``` fences at the end of the format instructions.
        int end = text.lastIndexOf("```");
        int start = text.lastIndexOf("```", end - 1);
        try {
            JsonNode schema = JSON.readTree(text.substring(start + 3, end));
            List<Book> books = booksFor(text);
            JsonNode value = "array".equals(schema.path("type").asString())
                    ? arrayFromSchema(schema.path("items"), books)
                    : objectFromSchema(schema, books.get(0));
            return ReplyRule.text(JSON.writeValueAsString(value));
        }
        catch (JacksonException e) { // unchecked in Jackson 3; caught here to fall back gracefully
            return ReplyRule.text("{}");
        }
    }

    private ArrayNode arrayFromSchema(JsonNode itemSchema, List<Book> books) {
        ArrayNode array = JSON.createArrayNode();
        books.forEach(b -> array.add(objectFromSchema(itemSchema, b)));
        return array;
    }

    /** Fills every property the schema declares; unknown properties get an empty value of the right type. */
    private ObjectNode objectFromSchema(JsonNode schema, Book book) {
        ObjectNode node = JSON.createObjectNode();
        schema.path("properties").properties().forEach(entry -> {
            String name = entry.getKey();
            String type = entry.getValue().path("type").asString();
            switch (name) {
                case "id" -> node.put(name, book.id());
                case "title" -> node.put(name, book.title());
                case "author" -> node.put(name, book.author());
                case "year" -> node.put(name, book.year());
                case "genre" -> node.put(name, book.genre());
                case "summary" -> node.put(name, book.summary());
                case "reason" -> node.put(name, "A " + book.genre() + " classic from " + book.year() + ".");
                default -> {
                    switch (type) {
                        case "integer", "number" -> node.put(name, 0);
                        case "boolean" -> node.put(name, false);
                        case "array" -> node.putArray(name);
                        default -> node.put(name, "");
                    }
                }
            }
        });
        return node;
    }

    /** ListOutputConverter: comma-separated titles. */
    Optional<AssistantMessage> listOutput(FakeRequest request) {
        String text = request.userText();
        if (!text.contains("comma-separated values")) {
            return Optional.empty();
        }
        return ReplyRule.text(booksFor(text).stream().map(Book::title).collect(Collectors.joining(", ")));
    }

    /** MapOutputConverter: a JSON object of title to author. */
    Optional<AssistantMessage> mapOutput(FakeRequest request) {
        String text = request.userText();
        if (!text.contains("java.util.HashMap")) {
            return Optional.empty();
        }
        ObjectNode node = JSON.createObjectNode();
        booksFor(text).forEach(b -> node.put(b.title(), b.author()));
        return ReplyRule.text(node.toString());
    }

    /** Books of the genre mentioned in the text (all books when no genre is mentioned). */
    private List<Book> booksFor(String text) {
        // Only look at the user's own words, not at the format instructions appended after them.
        String question = text.split("Your response should be|Respond with only", 2)[0];
        return catalog.genreMentionedIn(question).map(catalog::findByGenre)
                .filter(list -> !list.isEmpty())
                .orElse(catalog.findAll());
    }

    // ---------------------------------------------------------------- RAG

    /** ContextualQueryAugmenter with no documents: politely refuse, as the template asks. */
    Optional<AssistantMessage> emptyContextRefusal(FakeRequest request) {
        if (!request.userText().contains("outside your knowledge base")) {
            return Optional.empty();
        }
        return ReplyRule.text("I'm sorry, I can't answer that from the library's documents.");
    }

    /**
     * QuestionAnswerAdvisor and RetrievalAugmentationAdvisor: answer with the context sentence that
     * shares the most words with the question; "I don't know." when nothing overlaps.
     */
    Optional<AssistantMessage> answerFromContext(FakeRequest request) {
        String text = request.userText();
        if (!text.contains("Context information is below")) {
            return Optional.empty();
        }
        String query;
        String context;
        if (text.contains("Query:")) {
            // RetrievalAugmentationAdvisor layout: context first, "Query: ..." at the end.
            query = between(text, "Query:", "Answer:");
            context = between(text, DASHES, DASHES);
        }
        else {
            // QuestionAnswerAdvisor layout: the question first, then the context block.
            query = text.substring(0, text.indexOf("Context information is below"));
            // The dashes appear three times: in "surrounded by ----", then before and after the context.
            int first = text.indexOf(DASHES);
            int second = text.indexOf(DASHES, first + 1);
            int third = text.indexOf(DASHES, second + 1);
            context = text.substring(second + DASHES.length(), third > 0 ? third : text.length());
        }
        List<String> queryWords = Words.contentWords(query);
        String best = null;
        long bestScore = 0;
        for (String sentence : sentences(context)) {
            List<String> words = Words.contentWords(sentence);
            long score = queryWords.stream().distinct().filter(words::contains).count();
            if (score > bestScore) {
                best = sentence;
                bestScore = score;
            }
        }
        return ReplyRule.text(best == null ? "I don't know." : best);
    }

    /** Splits text into trimmed sentences ending in ".", "!" or "?". */
    static List<String> sentences(String text) {
        List<String> out = new ArrayList<>();
        for (String s : text.replace('\n', ' ').split("(?<=[.!?])\\s+")) {
            if (!s.isBlank()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- tool calling

    /** Second leg of a tool call: turn the tool results into a sentence. */
    Optional<AssistantMessage> toolResultSummary(FakeRequest request) {
        return request.lastToolResponse().map(trm -> {
            String facts = trm.getResponses().stream()
                    .map(ToolResponseMessage.ToolResponse::responseData)
                    .map(LibraryReplyRules::readable)
                    .collect(Collectors.joining("; "));
            return new AssistantMessage(persona(request) + "Here is what the library system says: " + facts);
        });
    }

    /** Tool results arrive as JSON; show strings without quotes and arrays as comma lists. */
    static String readable(String json) {
        try {
            JsonNode node = JSON.readTree(json);
            if (node.isString()) {
                return node.asString();
            }
            if (node.isArray()) {
                List<String> items = new ArrayList<>();
                node.forEach(n -> items.add(n.isString() ? n.asString() : n.toString()));
                return items.isEmpty() ? "nothing found" : String.join(", ", items);
            }
            return json.trim(); // objects: keep the tool's own JSON (exact numbers such as 2.00)
        }
        catch (JacksonException e) { // unchecked in Jackson 3; caught here to fall back gracefully
            return json; // not JSON: use as is
        }
    }

    /**
     * First leg: decide whether a tool is needed and with which arguments. A real model does the
     * same from the tool descriptions; the fake uses keywords and only calls tools it was given.
     */
    Optional<AssistantMessage> toolCaller(FakeRequest request) {
        if (request.tools().isEmpty() || lastMessageType(request) != MessageType.USER) {
            return Optional.empty();
        }
        String text = request.userText();
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        Optional<Book> book = catalog.findMentionedIn(text);
        if (lower.contains("reserve") && book.isPresent() && request.hasTool("reserveBook")) {
            return toolCall("reserveBook", Map.of("title", book.get().title()));
        }
        if ((lower.contains("available") || lower.contains("copies")) && book.isPresent()
                && request.hasTool("checkAvailability")) {
            return toolCall("checkAvailability", Map.of("title", book.get().title()));
        }
        Matcher by = BOOKS_BY.matcher(text);
        if (by.find() && request.hasTool("findBooksByAuthor")) {
            return toolCall("findBooksByAuthor", Map.of("author", by.group(1).trim()));
        }
        Matcher days = NUMBER.matcher(lower);
        if (lower.contains("late") && days.find() && request.hasTool("lateFee")) {
            return toolCall("lateFee", Map.of("daysLate", Integer.parseInt(days.group(1))));
        }
        return Optional.empty();
    }

    private static Optional<AssistantMessage> toolCall(String name, Map<String, Object> arguments) {
        try {
            // id, type ("function" as in the OpenAI API), tool name, JSON arguments.
            AssistantMessage.ToolCall call = new AssistantMessage.ToolCall(
                    "call-" + name, "function", name, JSON.writeValueAsString(arguments));
            // The builder is the public way to create a message that carries tool calls.
            return Optional.of(AssistantMessage.builder().content("").toolCalls(List.of(call)).build());
        }
        catch (JacksonException e) { // unchecked in Jackson 3; caught here to fall back gracefully
            throw new IllegalStateException(e);
        }
    }

    private static MessageType lastMessageType(FakeRequest request) {
        List<Message> messages = request.messages();
        return messages.isEmpty() ? null : messages.get(messages.size() - 1).getMessageType();
    }

    // ---------------------------------------------------------------- conversation

    /** Remembers names, but only through the conversation history that memory advisors add. */
    Optional<AssistantMessage> memory(FakeRequest request) {
        String text = request.userText();
        Matcher intro = MY_NAME_IS.matcher(text);
        if (intro.find()) {
            return ReplyRule.text(persona(request) + "Nice to meet you, " + intro.group(1) + "!");
        }
        if (!text.toLowerCase(java.util.Locale.ROOT).contains("what is my name")) {
            return Optional.empty();
        }
        // Search earlier user messages, newest first. Without a memory advisor there are none.
        List<Message> messages = request.messages();
        for (int i = messages.size() - 2; i >= 0; i--) {
            if (messages.get(i).getMessageType() == MessageType.USER) {
                Matcher m = MY_NAME_IS.matcher(messages.get(i).getText());
                if (m.find()) {
                    return ReplyRule.text(persona(request) + "Your name is " + m.group(1) + ".");
                }
            }
        }
        return ReplyRule.text(persona(request) + "I don't know your name yet.");
    }

    Optional<AssistantMessage> greeting(FakeRequest request) {
        List<String> words = Words.tokens(request.userText());
        if (words.contains("hello") || words.contains("hi")) {
            return ReplyRule.text(persona(request)
                    + "Hello! I am the library assistant. Ask me about books, loans or opening hours.");
        }
        return Optional.empty();
    }

    /** "Recommend a fantasy book ..." picks the first book of that genre the user did not mention. */
    Optional<AssistantMessage> recommendation(FakeRequest request) {
        String text = request.userText();
        if (!text.toLowerCase(java.util.Locale.ROOT).contains("recommend")) {
            return Optional.empty();
        }
        Optional<Book> mentioned = catalog.findMentionedIn(text);
        Book pick = booksFor(text).stream()
                .filter(b -> mentioned.map(m -> !m.equals(b)).orElse(true))
                .min(Comparator.comparingInt(b -> catalog.findAll().indexOf(b)))
                .orElse(catalog.findAll().get(0));
        return ReplyRule.text(persona(request) + "I recommend " + pick.label() + ".");
    }

    /** Catch-all: says what it understood, so advisor changes to the prompt stay visible. */
    Optional<AssistantMessage> fallback(FakeRequest request) {
        return ReplyRule.text(persona(request) + "I can help with books, loans and opening hours. You asked: \""
                + request.userText().trim() + "\"");
    }

    // ---------------------------------------------------------------- helpers

    /** "[friendly librarian] " when the system message sets a persona, else "". Shows system prompts work. */
    static String persona(FakeRequest request) {
        Matcher m = PERSONA.matcher(request.systemText());
        return m.find() ? "[" + m.group(1).trim() + "] " : "";
    }

    /** Text between two markers (first occurrence of each), trimmed; empty when a marker is missing. */
    static String between(String text, String from, String to) {
        int start = text.indexOf(from);
        if (start < 0) {
            return "";
        }
        start += from.length();
        int end = text.indexOf(to, start);
        return (end < 0 ? text.substring(start) : text.substring(start, end)).trim();
    }
}
