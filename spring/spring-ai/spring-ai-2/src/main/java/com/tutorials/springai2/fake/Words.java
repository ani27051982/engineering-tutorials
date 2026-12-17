package com.tutorials.springai2.fake;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Tiny, deterministic text utilities shared by the fake chat model and the fake embedding model.
 *
 * <p>Real models work on sub-word tokens learned from data. The fakes only need something that is
 * predictable and "good enough" to make similar sentences look similar: lower-case words, a short
 * stop-word list and a naive plural stemmer ("books" becomes "book").
 *
 * @author Animesh Kumar Dubey
 */
public final class Words {

    /** Words that carry no meaning for matching; removing them makes overlap scores meaningful. */
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "is", "are", "was", "were", "be", "been", "to", "of", "and", "or", "in", "on",
            "at", "for", "with", "by", "it", "its", "this", "that", "these", "those", "what", "which", "who",
            "whom", "how", "when", "where", "do", "does", "did", "can", "could", "i", "you", "me", "my",
            "your", "we", "our", "us", "as", "from", "there", "their", "any", "about", "please", "tell",
            "much", "many", "if", "not", "no", "will", "should", "would", "up", "has", "have", "had", "after",
            "same", "time", "per", "than", "so", "some", "all", "also", "into", "out", "each", "other", "one");

    private Words() {
        // utility class: no instances
    }

    /**
     * Splits text into lower-case, stemmed words. Punctuation and whitespace separate words;
     * letters and digits are kept, so "21" and "0.25" become words "21", "0" and "25".
     *
     * @param text any text, may be empty
     * @return the words in order of appearance (duplicates kept)
     */
    public static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        // Locale.ROOT: lower-casing must not depend on the machine's language (Turkish "I"!).
        for (String raw : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{Nd}]+")) {
            if (!raw.isEmpty()) {
                out.add(stem(raw));
            }
        }
        return out;
    }

    /**
     * Like {@link #tokens(String)} but without stop words: the words that say what a text is about.
     *
     * @param text any text
     * @return the content words in order of appearance
     */
    public static List<String> contentWords(String text) {
        return tokens(text).stream().filter(w -> !STOP_WORDS.contains(w)).toList();
    }

    /**
     * Naive plural stemmer: "books" becomes "book", "days" becomes "day", but "less" and "bus"
     * stay as they are. Good enough to make "loan periods" match "loan period".
     *
     * @param word a lower-case word
     * @return the word without a plural "s"
     */
    static String stem(String word) {
        if (word.length() > 3 && word.endsWith("s") && !word.endsWith("ss")) {
            return word.substring(0, word.length() - 1);
        }
        return word;
    }

    /**
     * Counts whitespace-separated words. The fake chat model reports this as "token" usage, which
     * keeps usage numbers deterministic and easy to check by hand in the tests.
     *
     * @param text any text, may be null
     * @return number of words, 0 for null or blank text
     */
    public static int count(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return text.trim().split("\\s+").length;
    }
}
