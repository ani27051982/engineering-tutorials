# 07-advanced-rag

Author: Animesh Kumar Dubey

Code: `src/main/java/com/tutorials/langchain4j/lesson07_advancedrag/`
Entry point: `AdvancedRagDemo`
Data: `kb/policies/*.txt` and `kb/catalog/*.txt`, indexed in two separate stores

## What it is

`DefaultRetrievalAugmentor` is a pipeline with five replaceable stages. Lesson 06 used only the
retriever and the injector; this lesson uses all of them:

| Stage | Interface | Used here |
|---|---|---|
| Transform the query | `QueryTransformer` | `CompressingQueryTransformer` (resolve "it" from chat memory), then `ExpandingQueryTransformer` (paraphrases), original query kept |
| Route each query | `QueryRouter` | `LanguageModelQueryRouter` (the model picks policies, catalog or both); `KeywordQueryRouter` as the cheap alternative |
| Retrieve | `ContentRetriever` | one `EmbeddingStoreContentRetriever` per store, wrapped in `RecordingRetriever` |
| Aggregate | `ContentAggregator` | `ReRankingContentAggregator`: reciprocal rank fusion, then a `ScoringModel`, `minScore` and `maxResults` |
| Inject | `ContentInjector` | `DefaultContentInjector` with `file_name` and `index` |

## Why it matters

Naive RAG fails in three predictable ways, and the demo shows each one against the same knowledge
base:

```
Q: How much time until my package shows up?
  naive:    I could not find that in the shop documents.             <- vocabulary mismatch
  advanced: Standard shipping within the EU takes 3 to 5 working days ... [shipping.txt#0]
Q: And how much does it cost?                                          <- follow-up question
  naive:    Return shipping is free for defective items, ... 4.90 EUR. [returns.txt#1]
  advanced: A full service costs 129 EUR ... [workshop.txt#1]
     policies <- "How much does the full service cost?" (3 hits)
Q: How much does the Aero Helmet cost?                                 <- wrong source
  naive:    Return shipping is free ...
  advanced: The Aero Helmet weighs 260 grams, ... costs 89.90 EUR. [helmets.txt#0]
     catalog <- "How much does the Aero Helmet cost?" (3 hits)
```

- The question says "package", the document says "shipping": the lexical embedding misses it.
  Expansion adds paraphrases with other words, and one of them hits.
- "it" means nothing without the conversation. Compression rewrites the follow-up into a standalone
  query using chat memory.
- The naive pipeline only knows the policies store. The router sends product questions to the
  catalog.
- The re-ranker scores every fused candidate against the original question and drops weak ones, so
  the passages the reader sees are the relevant ones, not merely the ones that shared words.

## How the code works

`AdvancedRag.augmentor(model, stores, options, log)` builds the full pipeline; `Options` switches
stages on and off for tests. `compressThenExpand` chains the two transformers and keeps the
compressed query next to its variants. `reRanker` sets a `querySelector` that re-ranks against the
original user message. `AdvancedRagModel` is the stand-in that answers the transformer and router
prompts (and `RagModel` from lesson 06 reads the passages). Its paraphrases are crude word swaps
("How much days until my ship shows up?"), which is enough to show the mechanism.

## Gotchas

- **Every stage is a model call.** One follow-up question here costs 6 model calls: compress,
  expand, one routing call **per query** (3 queries), and the answer. Measure latency and cost
  before turning everything on; a keyword router or a smaller model for the pipeline often wins.
- **`ExpandingQueryTransformer` returns only the model's variants.** The original query is dropped
  unless you add it back, as `compressThenExpand` does (pinned in `regression/NamedRegressionTest`).
- **`CompressingQueryTransformer` does nothing on the first turn,** without a model call, because
  there is no history to resolve against. It needs chat memory on the service (pinned).
- **`ReRankingContentAggregator` throws with several queries unless you set `querySelector`:** it
  cannot guess which query is the reference (pinned).
- **`LanguageModelQueryRouter` falls back to "do not route"** (retrieve nothing) when it cannot parse
  the answer; an empty context looks like "no information", not like an error. Consider the
  `ROUTE_TO_ALL` fallback strategy, and log routing decisions.
- **Retrieval runs in parallel** when there are several queries or retrievers. Anything stateful in a
  retriever must be thread-safe (the log is a `CopyOnWriteArrayList`), and the order of log lines
  varies; the demo and the golden file sort them.
- **Two `minScore`s.** The retriever's threshold filters by embedding similarity, the re-ranker's by
  the scoring model; they are on different scales and are tuned separately.

## How to run

```bash
make run-all     # or:
java -cp "target/classes:target/test-classes:$(cat target/classpath.txt)" \
  com.tutorials.langchain4j.lesson07_advancedrag.AdvancedRagDemo
mvn test -Dgroups=unit -Dtest=AdvancedRagTest
PGVECTOR_URL=postgresql://postgres@127.0.0.1:5433/ai mvn test -Dgroups=integration -Dtest=PgVectorRagIntegrationTest
```
