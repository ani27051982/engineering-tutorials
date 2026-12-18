package com.tutorials.langchain4j.fakes;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Word utilities shared by the fake models. One "token" is one whitespace-separated word: crude,
 * but deterministic and good enough to show how limits and windows behave.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class Words {

    /** Words that carry no meaning for retrieval or scoring. */
    public static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "is", "are", "was", "be", "to", "of", "and", "or", "in", "on", "at", "for",
            "with", "by", "do", "does", "did", "i", "you", "my", "your", "we", "our", "it", "its", "this",
            "that", "what", "how", "can", "if", "me", "from", "as", "will", "have", "has", "any", "about",
            "please", "tell", "much", "long", "there", "which", "when", "who", "until", "up", "many");

    private Words() {
    }

    /** Whitespace tokens of {@code text} (empty for null or blank). */
    public static List<String> tokens(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        return Arrays.asList(text.trim().split("\\s+"));
    }

    /** Number of tokens in {@code text}. */
    public static int count(String text) {
        return tokens(text).size();
    }

    /**
     * Lower-cased content words: punctuation stripped, stop words dropped and a naive plural
     * stemmer ("returns" becomes "return"), so related wording lands on the same terms.
     */
    public static List<String> contentWords(String text) {
        if (text == null) {
            return List.of();
        }
        return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
                .filter(w -> !w.isBlank())
                .filter(w -> !STOP_WORDS.contains(w))
                .map(Words::stem)
                .toList();
    }

    /**
     * Synonyms the "smart" fakes (reader model, re-ranker) understand and the cheap embedding model
     * does not. Each surface word maps to one concept; the first synonym listed per concept in
     * {@link #SURFACE_FORMS} is how documents usually say it.
     */
    public static final Map<String, String> CONCEPTS = Map.ofEntries(
            Map.entry("package", "shipping"), Map.entry("parcel", "shipping"), Map.entry("delivery", "shipping"),
            Map.entry("deliver", "shipping"), Map.entry("ship", "shipping"), Map.entry("shipping", "shipping"),
            Map.entry("refund", "return"), Map.entry("return", "return"), Map.entry("returned", "return"),
            Map.entry("fix", "service"), Map.entry("repair", "service"), Map.entry("service", "service"),
            Map.entry("tune", "service"), Map.entry("price", "cost"), Map.entry("cost", "cost"),
            Map.entry("guarantee", "warranty"), Map.entry("warranty", "warranty"),
            Map.entry("time", "duration"), Map.entry("take", "duration"));

    /** Surface forms per concept, used to generate query variants (query expansion). */
    public static final Map<String, List<String>> SURFACE_FORMS = Map.of(
            "shipping", List.of("shipping", "delivery", "ship"),
            "return", List.of("return", "refund", "returned"),
            "service", List.of("service", "repair", "workshop"),
            "cost", List.of("cost", "price", "costs"),
            "warranty", List.of("warranty", "guarantee", "defect"),
            "duration", List.of("takes", "time", "days"));

    /** Content words mapped to concepts (unknown words stay as they are). */
    public static List<String> concepts(String text) {
        return contentWords(text).stream().map(w -> CONCEPTS.getOrDefault(w, w)).toList();
    }

    /** Stemmed form of one word, as {@link #contentWords} produces it. */
    public static String stemmed(String word) {
        return stem(word.toLowerCase(Locale.ROOT));
    }

    private static String stem(String word) {
        if (word.length() > 4 && word.endsWith("ies")) {
            return word.substring(0, word.length() - 3) + "y";
        }
        if (word.length() > 3 && word.endsWith("s") && !word.endsWith("ss")) {
            return word.substring(0, word.length() - 1);
        }
        return word;
    }
}
