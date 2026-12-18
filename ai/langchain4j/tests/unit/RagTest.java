package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.FakeEmbeddingModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.lesson06_rag.RagBasics;
import com.tutorials.langchain4j.lesson06_rag.RagModel;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;

/**
 * Lesson 06 (06-rag): loading, splitting, ingesting, retrieving and citing, all in memory.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class RagTest {

    private final FakeEmbeddingModel embeddings = new FakeEmbeddingModel();

    private InMemoryEmbeddingStore<TextSegment> ingested() {
        InMemoryEmbeddingStore<TextSegment> store = RagBasics.inMemoryStore();
        RagBasics.ingest(RagBasics.load(RagBasics.POLICIES), embeddings, store);
        return store;
    }

    @Test
    void loaderReadsEveryFileSortedByName() {
        List<Document> documents = RagBasics.load(RagBasics.POLICIES);
        assertThat(documents).extracting(d -> d.metadata().getString(Document.FILE_NAME))
                .containsExactly("returns.txt", "shipping.txt", "warranty.txt", "workshop.txt");
    }

    @Test
    void splitterRespectsTheBudgetAndAddsIndexMetadata() {
        List<TextSegment> segments = RagBasics.splitter().splitAll(RagBasics.load(RagBasics.POLICIES));
        assertThat(segments).allSatisfy(s -> {
            assertThat(s.text().length()).isLessThanOrEqualTo(220);
            assertThat(s.metadata().getString("index")).isNotNull();
            assertThat(s.metadata().getString(Document.FILE_NAME)).isNotNull();
        });
    }

    @Test
    void retrieverReturnsTheRelevantPassageFirst() {
        List<Content> hits = RagBasics.retriever(ingested(), embeddings, 3, 0.55)
                .retrieve(Query.from("How long does standard shipping take?"));
        assertThat(hits.get(0).textSegment().text()).contains("Standard shipping within the EU");
        assertThat(hits.get(0).textSegment().metadata().getString(Document.FILE_NAME)).isEqualTo("shipping.txt");
    }

    @Test
    void minScoreFiltersUnrelatedQuestions() {
        assertThat(RagBasics.retriever(ingested(), embeddings, 3, 0.55).retrieve(Query.from("skateboards"))).isEmpty();
    }

    @Test
    void answersAreGroundedAndCitedFromRetrievedSources() {
        FakeChatModel model = RagModel.model();
        RagBasics.ShopQa qa = RagBasics.qa(model, RagBasics.augmentor(RagBasics.retriever(ingested(), embeddings, 3, 0.55)));
        RagBasics.CitedAnswer answer = RagBasics.cite(qa.ask("Can I return a worn helmet?"));
        assertThat(answer.answer()).contains("worn helmets cannot be returned").endsWith("[returns.txt#1]");
        assertThat(answer.citations().get(0).fileName()).isEqualTo("returns.txt");
        assertThat(answer.citations()).isSortedAccordingTo((a, b) -> Double.compare(b.score(), a.score()));
        // the injector rendered the metadata keys the model needs to cite
        assertThat(Requests.lastUserText(model.lastRequest()))
                .contains(RagModel.CONTEXT_MARKER).contains("file_name: returns.txt").contains("index: 1");
    }

    @Test
    void nothingRetrievedMeansNoAnswerAndNoCitations() {
        RagBasics.ShopQa qa = RagBasics.qa(RagModel.model(),
                RagBasics.augmentor(RagBasics.retriever(ingested(), embeddings, 3, 0.55)));
        RagBasics.CitedAnswer answer = RagBasics.cite(qa.ask("Do you sell skateboards?"));
        assertThat(answer.answer()).isEqualTo(RagModel.NO_ANSWER);
        assertThat(answer.citations()).isEmpty();
    }
}
