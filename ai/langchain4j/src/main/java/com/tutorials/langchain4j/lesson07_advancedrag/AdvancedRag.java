package com.tutorials.langchain4j.lesson07_advancedrag;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.tutorials.langchain4j.fakes.FakeEmbeddingModel;
import com.tutorials.langchain4j.fakes.FakeScoringModel;
import com.tutorials.langchain4j.lesson06_rag.RagBasics;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.DefaultRetrievalAugmentor;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.aggregator.ContentAggregator;
import dev.langchain4j.rag.content.aggregator.DefaultContentAggregator;
import dev.langchain4j.rag.content.aggregator.ReRankingContentAggregator;
import dev.langchain4j.rag.content.injector.DefaultContentInjector;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.rag.query.router.DefaultQueryRouter;
import dev.langchain4j.rag.query.router.LanguageModelQueryRouter;
import dev.langchain4j.rag.query.router.QueryRouter;
import dev.langchain4j.rag.query.transformer.CompressingQueryTransformer;
import dev.langchain4j.rag.query.transformer.DefaultQueryTransformer;
import dev.langchain4j.rag.query.transformer.ExpandingQueryTransformer;
import dev.langchain4j.rag.query.transformer.QueryTransformer;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.Result;
import dev.langchain4j.store.embedding.EmbeddingStore;

/**
 * Lesson 07: the stages of {@link DefaultRetrievalAugmentor}, each swappable:
 * <pre>
 * user message -> QueryTransformer -> queries -> QueryRouter -> retrievers (run per query)
 *              -> ContentAggregator (fuse, re-rank, cut) -> ContentInjector -> augmented message
 * </pre>
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class AdvancedRag {

    /** Classpath folder of the product catalogue. */
    public static final String CATALOG = "kb/catalog";

    /** Service with memory, so follow-up questions can be compressed. */
    public interface ShopQa {
        Result<String> ask(String question);
    }

    private AdvancedRag() {
    }

    /** Both knowledge bases, indexed in their own stores. */
    public record Stores(EmbeddingStore<TextSegment> policies, EmbeddingStore<TextSegment> catalog) {
    }

    public static Stores ingestBoth(EmbeddingModel embeddingModel,
                                    EmbeddingStore<TextSegment> policies, EmbeddingStore<TextSegment> catalog) {
        RagBasics.ingest(RagBasics.load(RagBasics.POLICIES), embeddingModel, policies);
        RagBasics.ingest(RagBasics.load(CATALOG), embeddingModel, catalog);
        return new Stores(policies, catalog);
    }

    /** In-memory variant used by the demo and the unit tests. */
    public static Stores inMemory() {
        return ingestBoth(new FakeEmbeddingModel(), RagBasics.inMemoryStore(), RagBasics.inMemoryStore());
    }

    /**
     * Wraps a retriever and records every query it receives, to make the invisible pipeline
     * visible (in production: a span per retrieval in your tracing system).
     */
    public static final class RecordingRetriever implements ContentRetriever {
        private final String name;
        private final ContentRetriever delegate;
        private final List<String> log;

        public RecordingRetriever(String name, ContentRetriever delegate, List<String> log) {
            this.name = name;
            this.delegate = delegate;
            this.log = log;
        }

        @Override
        public List<Content> retrieve(Query query) {
            List<Content> contents = delegate.retrieve(query);
            log.add(name + " <- \"" + query.text() + "\" (" + contents.size() + " hits)");
            return contents;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** Compress first (resolve "it" using chat memory), then expand; keeps the original query. */
    public static QueryTransformer compressThenExpand(ChatModel model, int variants) {
        CompressingQueryTransformer compress = new CompressingQueryTransformer(model);
        ExpandingQueryTransformer expand = new ExpandingQueryTransformer(model, variants);
        return query -> {
            List<Query> out = new ArrayList<>();
            for (Query compressed : compress.transform(query)) {
                out.add(compressed); // ExpandingQueryTransformer drops the input query; keep it
                for (Query variant : expand.transform(compressed)) {
                    if (out.stream().noneMatch(q -> q.text().equals(variant.text()))) {
                        out.add(variant);
                    }
                }
            }
            return out;
        };
    }

    /**
     * Re-ranks the fused candidates against the ORIGINAL user message. With several queries the
     * default query selector throws (which query should be the reference?), so one must be given.
     */
    public static ContentAggregator reRanker(double minScore, int maxResults) {
        return ReRankingContentAggregator.builder()
                .scoringModel(new FakeScoringModel())
                .querySelector(AdvancedRag::originalQuery)
                .minScore(minScore)
                .maxResults(maxResults)
                .build();
    }

    private static Query originalQuery(Map<Query, Collection<List<Content>>> queryToContents) {
        Query any = queryToContents.keySet().iterator().next();
        return any.metadata() != null && any.metadata().chatMessage() instanceof UserMessage user
                ? Query.from(user.singleText(), any.metadata())
                : any;
    }

    /** All knobs in one place, so tests can switch stages on and off. */
    public record Options(boolean transform, boolean llmRouter, boolean reRank) {
    }

    /** Builds the augmentor; {@code log} receives one line per retrieval. */
    public static RetrievalAugmentor augmentor(ChatModel model, Stores stores, Options options, List<String> log) {
        EmbeddingModel embeddings = new FakeEmbeddingModel();
        ContentRetriever policies = new RecordingRetriever("policies",
                RagBasics.retriever(stores.policies(), embeddings, 3, 0.55), log);
        ContentRetriever catalog = new RecordingRetriever("catalog",
                RagBasics.retriever(stores.catalog(), embeddings, 3, 0.55), log);

        Map<ContentRetriever, String> descriptions = new LinkedHashMap<>();
        descriptions.put(policies, "shop policies: shipping, returns, warranty and workshop services");
        descriptions.put(catalog, "product catalog: helmets, lights and bikes with prices and specs");
        QueryRouter router = options.llmRouter()
                ? new LanguageModelQueryRouter(model, descriptions)
                : new KeywordQueryRouter(policies, catalog);

        return DefaultRetrievalAugmentor.builder()
                .queryTransformer(options.transform() ? compressThenExpand(model, 3) : new DefaultQueryTransformer())
                .queryRouter(router)
                .contentAggregator(options.reRank() ? reRanker(0.4, 3) : new DefaultContentAggregator())
                .contentInjector(DefaultContentInjector.builder()
                        .metadataKeysToInclude(List.of(Document.FILE_NAME, "index"))
                        .build())
                .build();
    }

    /** Naive baseline: one retriever over the policies, no transformation, no re-ranking. */
    public static RetrievalAugmentor naive(Stores stores, List<String> log) {
        return DefaultRetrievalAugmentor.builder()
                .queryRouter(new DefaultQueryRouter(new RecordingRetriever("policies",
                        RagBasics.retriever(stores.policies(), new FakeEmbeddingModel(), 3, 0.55), log)))
                .contentInjector(DefaultContentInjector.builder()
                        .metadataKeysToInclude(List.of(Document.FILE_NAME, "index"))
                        .build())
                .build();
    }

    public static ShopQa qa(ChatModel model, RetrievalAugmentor augmentor) {
        return AiServices.builder(ShopQa.class)
                .chatModel(model)
                .chatMemory(MessageWindowChatMemory.withMaxMessages(10))
                .retrievalAugmentor(augmentor)
                .build();
    }

    /** A thread-safe log for {@link RecordingRetriever}. */
    public static List<String> newLog() {
        return new CopyOnWriteArrayList<>();
    }
}
