# 02: Indexes, retrievers and query engines

Author: Animesh Kumar Dubey

## What

A `VectorStoreIndex` over the handbook, queried three ways: a bare retriever (with
top-k and a metadata filter), a `RetrieverQueryEngine` with each response mode, and a
streaming engine. Then persistence to disk and back.

## Why

`index.as_query_engine()` hides three decisions: how many chunks to fetch, how to
fit them into prompts, and which LLM answers. Wiring the retriever and the response
synthesizer yourself makes each decision visible and testable, and stops anything
from falling back to `Settings` defaults.

## How the code works

* `build_index` embeds the handbook with `HashingEmbedding` and stable node ids.
* `retrieve` uses `VectorIndexRetriever(similarity_top_k=..., filters=...)`;
  `team_filter` builds `MetadataFilters` on the `team` key.
* `query_engine` wires `RetrieverQueryEngine(retriever, response_synthesizer)`;
  `synthesizer` wraps `get_response_synthesizer` and builds `NoText` directly.
* `RuleLLM` answers with the best matching context sentence; `MockLLM` echoes the
  prompt, which shows the exact context layout including metadata lines.
* `persist_and_reload` writes the docstore, index store and vector store as JSON and
  loads them back with the embedding model passed again.

## Response modes

| Mode | LLM calls for 3 chunks here | Use when |
|---|---|---|
| `compact` (default) | 1 | chunks fit one prompt; fewest calls |
| `refine` | 3 (one per chunk) | each chunk may change the answer; slow, costly |
| `tree_summarize` | 1 here (more when chunks overflow) | summaries over many chunks |
| `no_text` | 0 | you only want the retrieved nodes |

## Gotchas

* **`get_response_synthesizer(llm=..., response_mode=NO_TEXT)` drops `llm`** and
  resolves `Settings.llm` (OpenAI by default). Build `NoText(llm=...)` yourself
  (named regression).
* **Metadata goes into the LLM prompt** (`source: ...`, `team: ...`). Exclude keys
  the model should not see with `excluded_llm_metadata_keys`.
* **The embedding model is not persisted.** Reload with the same model and
  dimension; a different dimension raises, a different model of the same dimension
  silently returns poor results.
* **Similarity scores are model specific**: never compare them across models or
  hard-code thresholds without measuring.
* `top_k` too small loses the answer; too large dilutes the prompt. Tune it with the
  postprocessors in lesson 03 rather than in isolation.

## How to run

```bash
make test-unit PYTHON=/path/to/venv/bin/python     # tests/unit/test_indexes.py
PYTHONPATH=.:02-indexes-and-query-engines python -m indexes
```
