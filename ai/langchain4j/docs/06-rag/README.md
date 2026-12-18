# 06-rag

Author: Animesh Kumar Dubey

Code: `src/main/java/com/tutorials/langchain4j/lesson06_rag/`
Entry point: `RagDemo`
Data: `src/main/resources/kb/policies/*.txt` (the fictional shop's policies)

## What it is

Retrieval-augmented generation in LangChain4j's own terms:

1. **Ingest:** `ClassPathDocumentLoader` reads documents, `DocumentSplitters.recursive` cuts them
   into `TextSegment`s, an `EmbeddingModel` embeds them, an `EmbeddingStore` keeps them.
   `EmbeddingStoreIngestor` runs the three steps and reports embedding token usage.
2. **Retrieve:** `EmbeddingStoreContentRetriever` embeds the question and returns the top
   `maxResults` segments with a relevance score of at least `minScore`.
3. **Augment:** a `RetrievalAugmentor` (here `DefaultRetrievalAugmentor`) injects the retrieved
   content into the user message, and the AI service sends it to the model.

The same code runs on `InMemoryEmbeddingStore` (unit tests, demo) and `PgVectorEmbeddingStore`
(integration test against Postgres with pgvector).

## Why it matters

RAG is how a model answers from your documents instead of its training data. The parts that decide
quality are not the model: they are chunking, the score threshold, and whether the answer can be
traced back to a source. This lesson makes all three explicit and testable.

## How the code works

- `RagBasics.load` sorts documents by `file_name`, because directory listing order is not
  guaranteed and ingestion order shows up in ids and ties.
- `splitter()` is `recursive(220, 0)`: paragraphs first, then sentences, then words, 220 characters
  at most. Each segment gets `file_name` and `index` metadata.
- `augmentor(...)` uses `DefaultContentInjector` with `metadataKeysToInclude(file_name, index)`, so
  every passage reaches the model with its source. The default injector sends text only.
- `cite(Result<String>)` builds citations from `Result.sources()`, the content that was actually
  retrieved, with `ContentMetadata.SCORE`. Never trust citations the model writes on its own.
- `RagModel` is the stand-in reader: it answers only with a sentence from the injected passages, cites
  it as `[file#index]`, and says "I could not find that in the shop documents." when nothing was
  injected.
- `pgVectorStore(...)` builds the store from a `DataSource` (`datasourceBuilder()`), creates the table
  with the embedding model's dimension, and `PgVectorRagIntegrationTest` checks that answers,
  citations and scores match the in-memory store.

```
Q: Can I return a worn helmet?
A: Custom-built wheels and worn helmets cannot be returned, for hygiene and safety reasons. [returns.txt#1]
   source returns.txt#1 score=0.7357
   source returns.txt#0 score=0.5962
Q: Do you sell skateboards?
A: I could not find that in the shop documents.
```

## Gotchas

The first four are pinned in `regression/NamedRegressionTest`:

- **A relevance score of 0.5 means "unrelated", not "half relevant".** Scores are `(cosine + 1) / 2`,
  so orthogonal vectors score 0.5. `minScore(0.5)` lets noise through; the demo uses 0.55, tuned on
  this data. Tune it on yours with a labelled question set.
- **Re-running ingestion duplicates everything.** `EmbeddingStoreIngestor` gives each segment a
  random id, so a second run adds copies and the top results become twins. Delete by metadata (or
  drop and rebuild) before re-ingesting, or generate deterministic ids yourself.
- **Chat memory stores the augmented message.** With memory enabled, the retrieved passages are
  saved with the question and re-sent on every later turn (lesson 05).
- **`PgVectorEmbeddingStore.builder()` rejects a blank password.** Local Postgres often uses trust
  authentication; build from a `DataSource` with `datasourceBuilder()` instead.
- **The store's dimension must match the embedding model.** Changing models means a new table (not
  pinned).
- **No index by default.** `useIndex` is false, so search is a sequential scan, which is fine for
  thousands of rows and slow for millions. The store only knows IVFFlat; for HNSW create the index
  yourself.
- **The store creates the `vector` extension** unless told to skip it, which needs the right
  privileges. In locked-down databases create it once as an admin and set
  `skipCreateVectorExtension(true)`.
- **Chunk size is a retrieval decision.** Too large and one segment mixes topics (the shipping
  segment also matches "how long"); too small and a sentence loses its subject.

## How to run

```bash
make run-all     # or:
java -cp "target/classes:target/test-classes:$(cat target/classpath.txt)" \
  com.tutorials.langchain4j.lesson06_rag.RagDemo
mvn test -Dgroups=unit -Dtest=RagTest
PGVECTOR_URL=postgresql://postgres@127.0.0.1:5433/ai mvn test -Dgroups=integration -Dtest=PgVectorRagIntegrationTest
```
