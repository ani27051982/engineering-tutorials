package com.tutorials.langchain4j.lesson07_advancedrag;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.rag.query.router.QueryRouter;

/**
 * Lesson 07: a deterministic {@link QueryRouter}. No model call, so no latency, no cost and no
 * chance of an unparseable answer; the price is that it only knows the words you taught it. A
 * common production setup is keywords first and {@code LanguageModelQueryRouter} as the fallback.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class KeywordQueryRouter implements QueryRouter {

    private final ContentRetriever policies;
    private final ContentRetriever catalog;

    public KeywordQueryRouter(ContentRetriever policies, ContentRetriever catalog) {
        this.policies = policies;
        this.catalog = catalog;
    }

    @Override
    public Collection<ContentRetriever> route(Query query) {
        List<ContentRetriever> targets = new ArrayList<>();
        boolean catalogHit = AdvancedRagModel.aboutCatalog(query.text());
        if (AdvancedRagModel.aboutPolicies(query.text()) || !catalogHit) {
            targets.add(policies); // policies are the safe default
        }
        if (catalogHit) {
            targets.add(catalog);
        }
        return targets;
    }
}
