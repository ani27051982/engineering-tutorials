package com.tutorials.langchain4j.lesson06_rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.FakeScoringModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.fakes.Rule;
import com.tutorials.langchain4j.fakes.Rules;

/**
 * Lesson 06: the offline "reader" model for RAG.
 *
 * <p>It answers only from the context the retrieval augmentor injected ("Answer using the
 * following information:"), picks the sentence that overlaps most with the question and cites
 * where it came from ({@code [file#index]}). With no injected context it refuses, which is the
 * behaviour you want from a grounded assistant.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class RagModel {

    /** Marker that {@code DefaultContentInjector} puts in front of the retrieved content. */
    public static final String CONTEXT_MARKER = "Answer using the following information:";

    /** Answer when nothing relevant was retrieved. */
    public static final String NO_ANSWER = "I could not find that in the shop documents.";

    private static final Pattern BLOCK = Pattern.compile(
            "content: (.*?)\\nfile_name: (\\S+)\\nindex: (\\d+)", Pattern.DOTALL);

    private RagModel() {
    }

    /** A retrieved passage as the model sees it. */
    public record Passage(String text, String fileName, String index) {
        public String citation() {
            return "[" + fileName + "#" + index + "]";
        }
    }

    /** The grounded-answer rule (reusable by later lessons). */
    public static Rule groundedAnswer() {
        return Rules.when(r -> true, r -> answer(Requests.lastUserText(r)));
    }

    public static FakeChatModel model() {
        return FakeChatModel.withRules(groundedAnswer());
    }

    /** Splits the injected prompt into question and passages and answers from the best sentence. */
    public static String answer(String prompt) {
        int at = prompt.indexOf(CONTEXT_MARKER);
        if (at < 0) {
            return NO_ANSWER;
        }
        String question = prompt.substring(0, at).trim();
        List<Passage> passages = passages(prompt.substring(at + CONTEXT_MARKER.length()));
        record Candidate(String sentence, Passage passage, double score) {
        }
        List<Candidate> candidates = new ArrayList<>();
        for (Passage p : passages) {
            for (String sentence : p.text().split("(?<=\\.)\\s+")) {
                candidates.add(new Candidate(sentence.trim(), p, FakeScoringModel.overlap(sentence, question)));
            }
        }
        // highest overlap wins; ties go to the passage retrieved first (stable sort keeps order)
        return candidates.stream()
                .sorted(Comparator.comparingDouble(Candidate::score).reversed())
                .filter(c -> c.score() > 0)
                .findFirst()
                .map(c -> c.sentence() + " " + c.passage().citation())
                .orElse(NO_ANSWER);
    }

    /** Parses blocks rendered with metadata keys file_name and index. */
    public static List<Passage> passages(String context) {
        List<Passage> passages = new ArrayList<>();
        Matcher m = BLOCK.matcher(context);
        while (m.find()) {
            passages.add(new Passage(m.group(1).trim(), m.group(2), m.group(3)));
        }
        return passages;
    }
}
