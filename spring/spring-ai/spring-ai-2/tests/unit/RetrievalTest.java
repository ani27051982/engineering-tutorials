package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ClassPathResource;

import com.tutorials.springai2.embedding.SemanticSearch;
import com.tutorials.springai2.etl.IngestionPipeline;
import com.tutorials.springai2.evaluation.AnswerEvaluation;
import com.tutorials.springai2.fake.FakeChatModel;
import com.tutorials.springai2.rag.RagService;

import support.TestModels;

/**
 * Unit tests of embeddings, ETL, RAG and evaluation over a SimpleVectorStore built in the test.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RetrievalTest {

    private final FakeChatModel model = TestModels.chatModel();

    private final IngestionPipeline pipeline = new IngestionPipeline(
            new ClassPathResource("docs/library-policies.txt"), new ClassPathResource("docs/books.json"), model);

    private SimpleVectorStore loadedStore() {
        SimpleVectorStore store = SimpleVectorStore.builder(TestModels.embeddingModel()).build();
        pipeline.ingestInto(store);
        return store;
    }

    @Test
    void semanticSearchRanksBySharedMeaningfulWords() {
        SemanticSearch search = new SemanticSearch(TestModels.embeddingModel(), TestModels.catalog());
        assertThat(search.rankBooks("hacker in cyberspace", 1).get(0).book().title()).isEqualTo("Neuromancer");
        assertThat(search.similarity("white whale", "the white whale")).isEqualTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(search.embedAll(List.of("a", "b")).getResults()).hasSize(2);
    }

    @Test
    void readersProduceDocumentsWithMetadata() {
        List<Document> books = pipeline.readBooks();
        assertThat(books).hasSize(8);
        assertThat(books.get(0).getText()).startsWith("title: Dune");
        assertThat(books.get(0).getMetadata()).containsEntry("type", "book").containsEntry("genre", "science fiction");
        assertThat(pipeline.readPolicies().get(0).getMetadata()).containsEntry("source", "library-policies.txt");
    }

    @Test
    void splitterCutsThePolicyTextIntoChunks() {
        List<Document> chunks = pipeline.split(pipeline.readPolicies());
        assertThat(chunks).hasSizeGreaterThan(3);
        // Metadata of the parent document is copied to every chunk.
        assertThat(chunks).allSatisfy(c -> assertThat(c.getMetadata()).containsEntry("type", "policy"));
    }

    @Test
    void ingestionGivesStableIdsAndKeywords() {
        List<Document> docs = pipeline.ingestInto(list -> { });
        assertThat(docs.get(0).getId()).isEqualTo("policy-0");
        assertThat(docs.get(docs.size() - 1).getId()).isEqualTo("book-7");
        assertThat(docs.get(0).getMetadata()).containsKey("excerpt_keywords");
    }

    @Test
    void questionAnswerAdvisorAnswersFromPoliciesOnly() {
        RagService rag = new RagService(TestModels.clientBuilder(model), loadedStore());
        var response = rag.askPolicies("How long is the loan period?");
        assertThat(response.getResult().getOutput().getText()).isEqualTo("The standard loan period is 21 days.");
        List<Document> used = response.getMetadata().get("qa_retrieved_documents");
        assertThat(used).isNotEmpty().allSatisfy(d -> assertThat(d.getId()).startsWith("policy-"));
    }

    @Test
    void modularRagAnswersOrDeclines() {
        RagService rag = new RagService(TestModels.clientBuilder(model), loadedStore());
        assertThat(rag.askModular("When is the library open on Saturday?"))
                .isEqualTo("On Saturday the library is open from 10 am to 2 pm.");
        // Nothing similar enough in the store: the augmenter makes the model decline.
        assertThat(rag.askModular("Who won the football world cup?"))
                .isEqualTo("I'm sorry, I can't answer that from the library's documents.");
    }

    @Test
    void evaluatorsGradeGroundedness() {
        AnswerEvaluation eval = new AnswerEvaluation(TestModels.clientBuilder(model));
        List<Document> context = List.of(new Document("The standard loan period is 21 days."));
        assertThat(eval.relevancy("How long is the loan?", context, "The loan period is 21 days.").isPass()).isTrue();
        assertThat(eval.relevancy("How long is the loan?", context, "Dune is a novel.").isPass()).isFalse();
        assertThat(eval.factCheck("Late returns cost 0.25 euros per day.", "Late returns cost 0.25 euros per day").isPass()).isTrue();
        assertThat(eval.factCheck("Late returns cost 0.25 euros per day.", "Late returns cost 2 euros per day").isPass()).isFalse();
    }
}
