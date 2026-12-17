package com.tutorials.springai2.evaluation;

import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.FactCheckingEvaluator;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.evaluation.EvaluationResponse;
import org.springframework.stereotype.Service;

/**
 * Evaluation: using a model to grade answers ("LLM as a judge"), typically in tests.
 *
 * <p>{@link RelevancyEvaluator} asks whether an answer is in line with the retrieved context (catches
 * RAG answers that ignore the documents); {@link FactCheckingEvaluator} asks whether a claim is
 * supported by a document (catches hallucinations). Both send a grading prompt through a ChatClient
 * and read YES/NO. Use a strong model as the judge in real projects; here the fake grades by word
 * overlap, which is enough to see the mechanics.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class AnswerEvaluation {

    private final ChatClient.Builder judge;

    /**
     * Creates the service.
     *
     * @param builder builder for the judge's ChatClient
     */
    public AnswerEvaluation(ChatClient.Builder builder) {
        this.judge = builder;
    }

    /**
     * Is the answer relevant to the question, given the context?
     *
     * @param question the user's question
     * @param context  documents the answer was based on
     * @param answer   the answer to grade
     * @return pass/fail and score (1 or 0)
     */
    public EvaluationResponse relevancy(String question, List<Document> context, String answer) {
        RelevancyEvaluator evaluator = RelevancyEvaluator.builder().chatClientBuilder(judge).build();
        return evaluator.evaluate(new EvaluationRequest(question, context, answer));
    }

    /**
     * Is the claim supported by the document?
     *
     * @param document the source text
     * @param claim    the statement to check
     * @return pass/fail
     */
    public EvaluationResponse factCheck(String document, String claim) {
        FactCheckingEvaluator evaluator = FactCheckingEvaluator.builder(judge).build();
        return evaluator.evaluate(new EvaluationRequest(document, List.of(new Document(document)), claim));
    }
}
