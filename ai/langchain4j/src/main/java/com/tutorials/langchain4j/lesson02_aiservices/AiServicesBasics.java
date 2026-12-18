package com.tutorials.langchain4j.lesson02_aiservices;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.FakeStreamingChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.fakes.Rules;
import com.tutorials.langchain4j.fakes.Words;

import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.service.AiServices;

/**
 * Lesson 02: building AI services and the offline model that answers them.
 *
 * <p>The fake really parses the rendered prompts ("Translate to French: ..."), so a test that
 * passes proves the template was rendered the way you expect.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class AiServicesBasics {

    /** Minimal no-annotation service: the whole method argument is the user message. */
    public interface Assistant {
        String chat(String message);
    }

    private static final Map<String, Map<String, String>> DICTIONARY = Map.of(
            "french", Map.of("good morning", "Bonjour", "thank you", "Merci"),
            "spanish", Map.of("good morning", "Buenos dias", "thank you", "Gracias"));

    private static final Pattern TRANSLATE = Pattern.compile("Translate to (\\w+): (.+)", Pattern.DOTALL);
    private static final Pattern SUMMARIZE = Pattern.compile("Summarize in at most (\\d+) words: (.+)", Pattern.DOTALL);
    private static final Pattern REVERSE = Pattern.compile("Spell (\\S+) backwards");
    private static final Pattern SHOP = Pattern.compile("support assistant of ([^,]+),");

    private AiServicesBasics() {
    }

    /** The lesson's offline model. */
    public static FakeChatModel model() {
        return FakeChatModel.builder()
                .rule(Rules.when(r -> TRANSLATE.matcher(Requests.lastUserText(r)).matches(), AiServicesBasics::translate))
                .rule(Rules.when(r -> SUMMARIZE.matcher(Requests.lastUserText(r)).matches(), AiServicesBasics::summarize))
                .rule(Rules.when(r -> REVERSE.matcher(Requests.lastUserText(r)).matches(), AiServicesBasics::reverse))
                .rule(Rules.when(r -> SHOP.matcher(Requests.systemText(r)).find(), AiServicesBasics::shopAnswer))
                .rule(Rules.keyword("hello", "Hello! How can I help?"))
                .build();
    }

    /** Builds the annotated service; both models are optional on the builder, but each method needs its kind. */
    public static ShopAssistant shopAssistant(FakeChatModel model) {
        return AiServices.builder(ShopAssistant.class)
                .chatModel(model)
                .streamingChatModel(new FakeStreamingChatModel(model))
                .build();
    }

    /** The one-liner factory: fine for a service without memory, tools or RAG. */
    public static Assistant plainAssistant(FakeChatModel model) {
        return AiServices.create(Assistant.class, model);
    }

    private static String translate(ChatRequest request) {
        Matcher m = TRANSLATE.matcher(Requests.lastUserText(request));
        m.matches();
        String language = m.group(1).toLowerCase(Locale.ROOT);
        String text = m.group(2).trim().toLowerCase(Locale.ROOT);
        return DICTIONARY.getOrDefault(language, Map.of()).getOrDefault(text, "[no translation for '" + text + "']");
    }

    private static String summarize(ChatRequest request) {
        Matcher m = SUMMARIZE.matcher(Requests.lastUserText(request));
        m.matches();
        int max = Integer.parseInt(m.group(1));
        var words = Words.tokens(m.group(2));
        return words.size() <= max ? String.join(" ", words) : String.join(" ", words.subList(0, max)) + " ...";
    }

    private static String reverse(ChatRequest request) {
        Matcher m = REVERSE.matcher(Requests.lastUserText(request));
        m.matches();
        return new StringBuilder(m.group(1)).reverse().toString();
    }

    private static String shopAnswer(ChatRequest request) {
        Matcher m = SHOP.matcher(Requests.systemText(request));
        m.find();
        String shop = m.group(1).trim();
        String question = Requests.lastUserLower(request);
        if (question.contains("open")) {
            return shop + " is open Monday to Saturday, 9:00 to 18:00.";
        }
        if (question.contains("repair")) {
            return shop + " repairs any bike within three working days.";
        }
        return shop + " cannot answer that yet.";
    }
}
