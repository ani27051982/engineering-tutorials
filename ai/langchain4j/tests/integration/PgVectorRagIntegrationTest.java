package integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeEmbeddingModel;
import com.tutorials.langchain4j.lesson06_rag.RagBasics;
import com.tutorials.langchain4j.lesson06_rag.RagModel;
import com.tutorials.langchain4j.lesson07_advancedrag.AdvancedRag;
import com.tutorials.langchain4j.lesson07_advancedrag.AdvancedRagModel;
import com.tutorials.langchain4j.support.PostgresUrl;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;

import support.Pg;

/**
 * Lessons 06 and 07 against a real pgvector database: the same pipelines, with
 * {@code PgVectorEmbeddingStore} in place of the in-memory store. Skipped only when
 * {@code PGVECTOR_URL} is unset. Tables are {@code langchain4j_*} and dropped afterwards.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("integration")
class PgVectorRagIntegrationTest {

    private static final List<String> QUESTIONS = List.of(
            "How long does standard shipping take?",
            "Can I return a worn helmet?",
            "Does the warranty cover crash damage?",
            "Do you sell skateboards?");

    private final FakeEmbeddingModel embeddings = new FakeEmbeddingModel();
    private final List<String> tables = new ArrayList<>();
    private PostgresUrl url;

    @BeforeEach
    void connect() {
        url = Pg.urlOrSkip();
    }

    @AfterEach
    void dropTables() {
        tables.forEach(t -> Pg.dropTable(url, t));
        tables.forEach(t -> assertThat(Pg.tableExists(url, t)).isFalse());
    }

    private PgVectorEmbeddingStore store(String purpose) {
        String table = Pg.tableName(purpose);
        tables.add(table);
        return RagBasics.pgVectorStore(url, table, true);
    }

    private static RagBasics.ShopQa qa(EmbeddingStore<TextSegment> store, FakeEmbeddingModel embeddings) {
        return RagBasics.qa(RagModel.model(), RagBasics.augmentor(RagBasics.retriever(store, embeddings, 3, 0.55)));
    }

    @Test
    void pgvectorGivesTheSameCitedAnswersAsTheInMemoryStore() {
        PgVectorEmbeddingStore pg = store("rag");
        var memory = RagBasics.inMemoryStore();
        RagBasics.ingest(RagBasics.load(RagBasics.POLICIES), embeddings, pg);
        RagBasics.ingest(RagBasics.load(RagBasics.POLICIES), embeddings, memory);
        assertThat(Pg.tableExists(url, tables.get(0))).isTrue();

        for (String question : QUESTIONS) {
            RagBasics.CitedAnswer fromPg = RagBasics.cite(qa(pg, embeddings).ask(question));
            RagBasics.CitedAnswer fromMemory = RagBasics.cite(qa(memory, embeddings).ask(question));
            assertThat(fromPg.answer()).as(question).isEqualTo(fromMemory.answer());
            assertThat(fromPg.citations()).as(question).hasSameSizeAs(fromMemory.citations());
            for (int i = 0; i < fromPg.citations().size(); i++) {
                assertThat(fromPg.citations().get(i).fileName()).isEqualTo(fromMemory.citations().get(i).fileName());
                assertThat(fromPg.citations().get(i).score())
                        .isCloseTo(fromMemory.citations().get(i).score(), org.assertj.core.data.Offset.offset(1e-3));
            }
        }
    }

    @Test
    void segmentsAndMetadataSurviveTheRoundTrip() {
        PgVectorEmbeddingStore pg = store("meta");
        RagBasics.ingest(RagBasics.load(RagBasics.POLICIES), embeddings, pg);
        RagBasics.CitedAnswer answer = RagBasics.cite(qa(pg, embeddings).ask("Does the warranty cover crash damage?"));
        assertThat(answer.answer()).endsWith("[warranty.txt#1]");
        assertThat(answer.citations().get(0).index()).isEqualTo(1);
    }

    @Test
    void advancedRagRunsOverTwoPgvectorTables() {
        AdvancedRag.Stores stores = AdvancedRag.ingestBoth(embeddings, store("policies"), store("catalog"));
        List<String> log = AdvancedRag.newLog();
        AdvancedRag.ShopQa qa = AdvancedRag.qa(AdvancedRagModel.model(), AdvancedRag.augmentor(
                AdvancedRagModel.model(), stores, new AdvancedRag.Options(true, true, true), log));
        assertThat(qa.ask("How much does the Aero Helmet cost?").content()).contains("89.90 EUR");
        assertThat(log).allMatch(l -> l.startsWith("catalog"));
        qa.ask("Tell me about the full service.");
        assertThat(qa.ask("And how much does it cost?").content()).contains("129 EUR");
    }
}
