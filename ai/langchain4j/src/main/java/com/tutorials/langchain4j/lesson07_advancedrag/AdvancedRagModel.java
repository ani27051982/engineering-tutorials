package com.tutorials.langchain4j.lesson07_advancedrag;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.fakes.Rules;
import com.tutorials.langchain4j.fakes.Words;
import com.tutorials.langchain4j.lesson06_rag.RagModel;

import dev.langchain4j.model.chat.request.ChatRequest;

/**
 * Lesson 07: the offline model behind the advanced RAG steps. Each LangChain4j component sends its
 * own prompt (see the {@code DEFAULT_PROMPT_TEMPLATE} constants of {@code CompressingQueryTransformer},
 * {@code ExpandingQueryTransformer} and {@code LanguageModelQueryRouter}); this fake recognises
 * each prompt and answers in the exact format the component parses.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class AdvancedRagModel {

    /** Topics the compressor can resolve "it" to, most specific first. */
    private static final List<String> TOPICS = List.of(
            "express shipping", "standard shipping", "full service", "basic service", "aero helmet",
            "commuter helmet", "beam 800", "gravel one", "city e", "warranty", "returns");

    /** Words that point at the product catalogue rather than the policies. */
    private static final Set<String> CATALOG_WORDS = Set.of(
            "helmet", "light", "lumen", "bike", "weigh", "size", "range", "motor", "aero", "beam", "gravel", "tyre");

    /** Concepts that point at the policies. */
    private static final Set<String> POLICY_CONCEPTS = Set.of("shipping", "return", "warranty", "service");

    private static final Pattern USER_QUERY = Pattern.compile("User query: (.*)");
    private static final Pattern VERSIONS = Pattern.compile("Generate (\\d+) different versions");
    private static final Pattern OPTION = Pattern.compile("^(\\d+): (.*)$", Pattern.MULTILINE);

    private AdvancedRagModel() {
    }

    public static FakeChatModel model() {
        return FakeChatModel.builder()
                .rule(Rules.when(r -> Requests.lastUserText(r).contains("Reformulate this query"), AdvancedRagModel::compress))
                .rule(Rules.when(r -> VERSIONS.matcher(Requests.lastUserText(r)).find(), AdvancedRagModel::expand))
                .rule(Rules.when(r -> Requests.lastUserText(r).contains("most suitable data source"), AdvancedRagModel::route))
                .rule(RagModel.groundedAnswer())
                .build();
    }

    private static String userQuery(ChatRequest request) {
        Matcher m = USER_QUERY.matcher(Requests.lastUserText(request));
        return m.find() ? m.group(1).trim() : "";
    }

    /** Replaces "it" with the most recent topic of the conversation and drops a leading "And". */
    private static String compress(ChatRequest request) {
        String prompt = Requests.lastUserText(request);
        String conversation = prompt.substring(prompt.indexOf("Conversation:"), prompt.indexOf("User query:"))
                .toLowerCase(Locale.ROOT);
        String query = userQuery(request).replaceFirst("(?i)^and\\s+", "");
        String topic = null;
        int bestAt = -1;
        for (String t : TOPICS) {
            int at = conversation.lastIndexOf(t);
            if (at > bestAt) {
                bestAt = at;
                topic = t;
            }
        }
        if (topic == null) {
            return query;
        }
        String resolved = query.replaceAll("(?i)\\bit\\b", "the " + topic);
        return Character.toUpperCase(resolved.charAt(0)) + resolved.substring(1);
    }

    /** n variants, each swapping known words for the i-th surface form of their concept. */
    private static String expand(ChatRequest request) {
        Matcher n = VERSIONS.matcher(Requests.lastUserText(request));
        n.find();
        int count = Integer.parseInt(n.group(1));
        String query = userQuery(request);
        List<String> variants = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            StringBuilder sb = new StringBuilder();
            for (String token : query.split(" ")) {
                String bare = token.replaceAll("[^A-Za-z]", "");
                String concept = Words.CONCEPTS.get(Words.stemmed(bare));
                List<String> forms = concept == null ? null : Words.SURFACE_FORMS.get(concept);
                sb.append(sb.isEmpty() ? "" : " ")
                        .append(forms == null ? token : token.replace(bare, forms.get(i % forms.size())));
            }
            variants.add(sb.toString());
        }
        return String.join("\n", new LinkedHashSet<>(variants));
    }

    /** "1", "2" or "1, 2" depending on whether the query is about policies, products or both. */
    private static String route(ChatRequest request) {
        String prompt = Requests.lastUserText(request);
        List<String> concepts = Words.concepts(userQuery(request));
        boolean catalog = concepts.stream().anyMatch(CATALOG_WORDS::contains);
        boolean policy = concepts.stream().anyMatch(POLICY_CONCEPTS::contains);
        String policiesId = null;
        String catalogId = null;
        Matcher m = OPTION.matcher(prompt);
        while (m.find()) {
            if (m.group(2).toLowerCase(Locale.ROOT).contains("catalog")) {
                catalogId = m.group(1);
            } else {
                policiesId = m.group(1);
            }
        }
        if (catalog && policy) {
            return policiesId + ", " + catalogId;
        }
        return catalog ? catalogId : policiesId;
    }

    /** The same routing decision without an LLM (used by {@link KeywordQueryRouter}). */
    static boolean aboutCatalog(String query) {
        return Words.concepts(query).stream().anyMatch(CATALOG_WORDS::contains);
    }

    static boolean aboutPolicies(String query) {
        return Words.concepts(query).stream().anyMatch(POLICY_CONCEPTS::contains);
    }
}
