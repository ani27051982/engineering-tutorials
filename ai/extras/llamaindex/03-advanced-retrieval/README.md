# 03: Advanced retrieval

Author: Animesh Kumar Dubey

## What

Retrieve wide (8 chunks), then narrow with a chain of node postprocessors, and decide
where to look with a router or a sub-question engine.

## Why

The demo question "Is a duplicate charge refunded after 30 days?" shows the problem:
plain vector search ranks the data retention page first, because it also says
"30 days". A similarity cutoff removes the noise, the LLM re-ranker puts the refund
policy first, and the answer comes from the right chunk. Routing and sub-questions
handle questions that span several sources.

## How the code works

* `postprocess` runs `SimilarityPostprocessor`, optionally `ExcludeKeywords`, then
  `LLMRerank` (top 3) and `LongContextReorder`, recording survivors after each step.
* `ExcludeKeywords` is a ten-line custom `BaseNodePostprocessor`.
* `reranking_engine` puts the same chain inside a `RetrieverQueryEngine`.
* `handbook_tools` wraps one engine per team as a `QueryEngineTool` with a name and a
  description: the description is what the selector and question generator read.
* `router_engine` uses `LLMSingleSelector`; `sub_question_engine` uses
  `LLMQuestionGenerator` and answers sub-questions in order (`use_async=False`).
* `RuleLLM` answers the real default prompts: `Doc: N, Relevance: M` lines for the
  re-ranker, a JSON choice for the selector, a JSON `items` list for sub-questions.

## Gotchas

* **`LLMRerank` drops every node the LLM does not mention**, not just the low ones.
  An LLM that answers in the wrong format empties your context.
* **Re-ranking costs one LLM call per batch** (`choice_batch_size`, default 10).
  Retrieve wide, cut by similarity first, then re-rank.
* **`KeywordNodePostprocessor` needs spaCy** and fails only on first use, not when
  built (named regression). Write a small postprocessor when you need exact rules.
* **Order matters**: `LongContextReorder` puts the best node first and the second
  best last; applying it before re-ranking is wasted.
* **Tool descriptions are prompts.** Vague descriptions route badly; test routing
  with a table of questions, as `test_router_picks_one_engine_per_question` does.
* `SubQuestionQueryEngine` defaults to `use_async=True` and `verbose=True`; set both
  on purpose. Async sub-queries give the same answer here (integration test).

## How to run

```bash
make test-unit PYTHON=/path/to/venv/bin/python     # tests/unit/test_advanced.py
PYTHONPATH=.:03-advanced-retrieval python -m advanced
```
