package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.FakeEmbeddingModel;
import com.tutorials.langchain4j.fakes.FakeScoringModel;
import com.tutorials.langchain4j.fakes.Rules;
import com.tutorials.langchain4j.fakes.WordTokenCountEstimator;
import com.tutorials.langchain4j.fakes.Words;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.store.embedding.CosineSimilarity;
import dev.langchain4j.store.embedding.RelevanceScore;

/**
 * The stand-in models are part of the lesson, so they get tests of their own: if a fake drifts,
 * every lesson built on it drifts too.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class FakesTest {

    @Test
    void chatModelAnswersFromTheFirstMatchingRuleElseTheFallback() {
        FakeChatModel model = FakeChatModel.withRules(Rules.keyword("hello", "Hi there."));
        assertThat(model.chat("Hello!")).isEqualTo("Hi there.");
        assertThat(model.chat("Something else")).isEqualTo("I do not know.");
        assertThat(model.requests()).hasSize(2);
    }

    @Test
    void scriptedModelRepeatsItsLastReply() {
        FakeChatModel model = FakeChatModel.scripted("one", "two");
        assertThat(List.of(model.chat("a"), model.chat("b"), model.chat("c"))).containsExactly("one", "two", "two");
    }

    @Test
    void maxOutputTokensTruncatesByWordsAndReportsLength() {
        FakeChatModel model = FakeChatModel.scripted("one two three four five");
        ChatResponse response = model.chat(ChatRequest.builder()
                .messages(UserMessage.from("count")).maxOutputTokens(2).build());
        assertThat(response.aiMessage().text()).isEqualTo("one two");
        assertThat(response.finishReason()).isEqualTo(FinishReason.LENGTH);
    }

    @Test
    void stopSequencesCutTheAnswer() {
        FakeChatModel model = FakeChatModel.scripted("first part. STOP second part");
        ChatResponse response = model.chat(ChatRequest.builder()
                .messages(UserMessage.from("x")).stopSequences(List.of(" STOP")).build());
        assertThat(response.aiMessage().text()).isEqualTo("first part.");
    }

    @Test
    void tokenUsageCountsWords() {
        FakeChatModel model = FakeChatModel.scripted("a b c");
        ChatResponse response = model.chat(ChatRequest.builder().messages(UserMessage.from("one two")).build());
        assertThat(response.tokenUsage().inputTokenCount()).isEqualTo(2);
        assertThat(response.tokenUsage().outputTokenCount()).isEqualTo(3);
    }

    @Test
    void embeddingsAreDeterministicNormalisedAndSized() {
        FakeEmbeddingModel model = new FakeEmbeddingModel();
        Embedding first = model.embed("Express shipping arrives tomorrow").content();
        Embedding again = model.embed("Express shipping arrives tomorrow").content();
        assertThat(first.vector()).containsExactly(again.vector());
        assertThat(first.dimension()).isEqualTo(FakeEmbeddingModel.DIMENSION).isEqualTo(model.dimension());
        double norm = 0;
        for (float v : first.vector()) {
            norm += v * v;
        }
        assertThat(norm).isCloseTo(1.0, within(1e-5));
    }

    @Test
    void sharedWordsMakeTextsSimilarAndUnrelatedTextsScoreAboutHalf() {
        FakeEmbeddingModel model = new FakeEmbeddingModel();
        Embedding query = model.embed("standard shipping days").content();
        double related = RelevanceScore.fromCosineSimilarity(CosineSimilarity.between(query,
                model.embed("Standard shipping takes 3 to 5 working days").content()));
        double unrelated = RelevanceScore.fromCosineSimilarity(CosineSimilarity.between(query,
                model.embed("helmet sizes medium large").content()));
        assertThat(related).isGreaterThan(0.7);
        assertThat(unrelated).isCloseTo(0.5, within(0.05));
    }

    @Test
    void embedAllKeepsOrder() {
        FakeEmbeddingModel model = new FakeEmbeddingModel();
        List<Embedding> all = model.embedAll(List.of(TextSegment.from("a b"), TextSegment.from("c d"))).content();
        assertThat(all.get(1).vector()).containsExactly(model.embed("c d").content().vector());
    }

    @Test
    void scoringModelMeasuresConceptOverlapIncludingSynonyms() {
        assertThat(FakeScoringModel.overlap("We deliver within 3 days", "how long does shipping take")).isPositive();
        assertThat(FakeScoringModel.overlap("Helmets come in sizes", "refund policy")).isZero();
        FakeScoringModel scorer = new FakeScoringModel();
        assertThat(scorer.score("A full service costs 129 EUR", "service price").content()).isEqualTo(1.0);
    }

    @Test
    void conceptsMapSynonymsToOneConcept() {
        assertThat(Words.concepts("parcel delivery")).contains("shipping");
        assertThat(Words.concepts("refund")).contains("return");
    }

    @Test
    void tokenEstimatorCountsWordsPlusOverhead() {
        WordTokenCountEstimator estimator = new WordTokenCountEstimator();
        assertThat(estimator.estimateTokenCountInText("one two three")).isEqualTo(3);
        assertThat(estimator.estimateTokenCountInMessage(UserMessage.from("one two")))
                .isEqualTo(2 + WordTokenCountEstimator.PER_MESSAGE_OVERHEAD);
    }
}
