package com.tutorials.langchain4j.fakes;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.scoring.ScoringModel;

/**
 * STAND-IN, not a LangChain4j class: a deterministic re-ranker ("cross-encoder") for offline lessons.
 *
 * <p>Score = share of the query's distinct concepts ({@link Words#concepts}) that the segment
 * contains, in [0, 1]. Concepts fold synonyms ("parcel" and "delivery" both mean shipping), which
 * stands in for the extra understanding a real cross-encoder (Cohere Rerank, a local ONNX model)
 * has over a cheap bi-encoder embedding. That gap is the whole reason re-ranking exists.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class FakeScoringModel implements ScoringModel {

    @Override
    public Response<List<Double>> scoreAll(List<TextSegment> segments, String query) {
        return Response.from(segments.stream().map(s -> overlap(s.text(), query)).toList());
    }

    /** Concept-overlap score of one passage, rounded to 4 decimals so golden files stay readable. */
    public static double overlap(String passage, String query) {
        Set<String> queryWords = new HashSet<>(Words.concepts(query));
        if (queryWords.isEmpty()) {
            return 0.0;
        }
        Set<String> passageWords = new HashSet<>(Words.concepts(passage));
        long hits = queryWords.stream().filter(passageWords::contains).count();
        return Math.round(10_000.0 * hits / queryWords.size()) / 10_000.0;
    }
}
