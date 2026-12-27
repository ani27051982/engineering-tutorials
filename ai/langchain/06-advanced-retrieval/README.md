# 06. Advanced retrieval

Author: Animesh Kumar Dubey

## What it is

Five techniques that fix specific failures of plain top-k vector search, each a small
`BaseRetriever` or `BaseDocumentCompressor` built on lesson 05's store and corpus.

- `lc_retrieval/multi_query.py`: a model writes alternative queries; search with each and take
  the union, deduplicated by id. Fixes vocabulary mismatch ("money back" vs "refund").
- `lc_retrieval/rerank.py`: fetch many candidates cheaply, reorder them with a better scorer,
  keep the top few. `LexicalReranker` is a deterministic stand-in for a cross-encoder behind the
  same `BaseDocumentCompressor` interface that real reranker integrations implement.
- `lc_retrieval/parent_document.py`: search small child chunks, return their whole parent
  page. Precise matching, full context.
- `lc_retrieval/hybrid.py`: BM25 keyword search plus vector search, merged with reciprocal rank
  fusion (RRF). Fixes exact tokens such as `SEV1` or `429` that embeddings blur.
- `lc_retrieval/mmr.py`: maximal marginal relevance against near-duplicate chunks.

## Why it matters

When a RAG answer is wrong, the cause is usually retrieval: the right chunk was not in the top
k. Each technique here trades latency or cost (an extra model call, a rerank pass, a second
index) for recall or precision, and the demo shows a concrete query each one fixes.

## How the code works

The demo runs one query per technique against the handbook:

| Query | Plain vector search | With the technique |
|---|---|---|
| "How long until I get my money back?" | on-call and deployment chunks | multi-query adds the refund chunks |
| "Who must approve a large refund?" | `refunds#1` is fourth | reranking puts `refunds#1` first |
| "What is a SEV1?" | refund chunks | hybrid RRF puts `incidents#2` first |
| "How long is a break glass session?" | three small child chunks of one page | the whole `production-access` page, then `deployments` |
| refund timing, with FAQ and macro copies added | three copies of the same fact | MMR drops one copy at `lambda_mult=0.8`; at 0.5 it keeps a single copy, but also lets in an unrelated chunk |

`MultiQueryRetriever` passes `run_manager.get_child()` as callbacks, so the rewrite and every
sub-search appear nested under it in traces. `reciprocal_rank_fusion` scores a document as the
sum of `w / (60 + rank)` over the rankings it appears in, and breaks ties by first appearance so
the result is deterministic. `ParentDocumentRetriever` stores parents in an `InMemoryStore`
(swap in Redis or Postgres in production) and repeats the heading on every child chunk.

## Gotchas

- `MultiQueryRetriever`, `EnsembleRetriever`, `ContextualCompressionRetriever` and
  `BM25Retriever` are no longer in `langchain` 1.x. They live in `langchain-classic` and
  `langchain-community`. This lesson builds the same ideas from `langchain-core` base classes.
- Never add scores from different retrievers: BM25 is unbounded and cosine is between -1 and 1.
  Fuse ranks (RRF), or normalize carefully.
- A reranker must not mutate the documents it was given; retrievers and caches may share them.
  `LexicalReranker` copies each document before writing `relevance_score` (a named regression).
- `Document.id` is optional. Fusing and deduplicating by `str(doc.id)` turns every document
  without an id into the same document; `doc_key` falls back to the text.
- Models ignore "write 3 queries". Cap the list in code.
- MMR needs `fetch_k` well above `k`, or there is nothing to choose from. `lambda_mult=1` is
  plain similarity, `0` is maximum diversity.
- Child chunks that contain only a heading ("## Rollback") match many unrelated queries. Build
  children from sections and keep the heading with the body.
- The stand-in embeddings ignore tokens with digits, as many real embedding models effectively
  do for rare codes; that is what makes the hybrid example honest.

## How to run

```bash
make run L=06
python -m pytest tests/unit/test_06_advanced_retrieval.py
```
