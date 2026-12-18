package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collection;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.lesson07_advancedrag.AdvancedRag;
import com.tutorials.langchain4j.lesson07_advancedrag.AdvancedRagModel;
import com.tutorials.langchain4j.lesson07_advancedrag.KeywordQueryRouter;
import com.tutorials.langchain4j.lesson06_rag.RagModel;

import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;

/**
 * Lesson 07 (07-advanced-rag): query transformation, routing and re-ranking.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class AdvancedRagTest {

    private static final AdvancedRag.Stores STORES = AdvancedRag.inMemory();

    private AdvancedRag.ShopQa advanced(List<String> log) {
        return AdvancedRag.qa(AdvancedRagModel.model(), AdvancedRag.augmentor(
                AdvancedRagModel.model(), STORES, new AdvancedRag.Options(true, true, true), log));
    }

    @Test
    void naivePipelineMissesASynonymTheAdvancedOneFinds() {
        String question = "How much time until my package shows up?";
        AdvancedRag.ShopQa naive = AdvancedRag.qa(AdvancedRagModel.model(), AdvancedRag.naive(STORES, AdvancedRag.newLog()));
        assertThat(naive.ask(question).content()).isEqualTo(RagModel.NO_ANSWER);
        assertThat(advanced(AdvancedRag.newLog()).ask(question).content()).contains("Standard shipping");
    }

    @Test
    void compressionResolvesAFollowUpQuestion() {
        List<String> log = AdvancedRag.newLog();
        AdvancedRag.ShopQa qa = advanced(log);
        qa.ask("Tell me about the full service.");
        log.clear();
        assertThat(qa.ask("And how much does it cost?").content()).contains("129 EUR");
        assertThat(log).anyMatch(l -> l.contains("\"How much does the full service cost?\""));
    }

    @Test
    void expansionKeepsTheOriginalQueryNextToTheVariants() {
        Query original = Query.from("Tell me about the full service.");
        Collection<Query> queries = AdvancedRag.compressThenExpand(AdvancedRagModel.model(), 3).transform(original);
        assertThat(queries).contains(original).hasSizeGreaterThan(1);
    }

    @Test
    void llmRouterSendsCatalogQuestionsToTheCatalogOnly() {
        List<String> log = AdvancedRag.newLog();
        advanced(log).ask("How much does the Aero Helmet cost?");
        assertThat(log).isNotEmpty().allMatch(l -> l.startsWith("catalog"));
    }

    @Test
    void keywordRouterIsTheCheapAlternative() {
        ContentRetriever policies = query -> List.of();
        ContentRetriever catalog = query -> List.of();
        KeywordQueryRouter router = new KeywordQueryRouter(policies, catalog);
        assertThat(router.route(Query.from("Which helmet sizes are there?"))).containsExactly(catalog);
        assertThat(router.route(Query.from("What is the refund policy?"))).containsExactly(policies);
    }

    @Test
    void reRankerDropsPassagesBelowItsThreshold() {
        List<String> log = AdvancedRag.newLog();
        var result = advanced(log).ask("Tell me about the full service.");
        assertThat(result.sources()).isNotEmpty().hasSizeLessThanOrEqualTo(3);
        assertThat(result.sources()).allSatisfy(c -> assertThat(c.textSegment().text()).isNotBlank());
    }
}
