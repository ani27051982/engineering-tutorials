# LangChain 1.x in Python

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/ai--langchain.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/ai.yml)

Author: Animesh Kumar Dubey

Eight lessons on building with LangChain 1.x the way you would in production: messages and
streaming, LCEL composition with retries and fallbacks, structured output that survives bad
model replies, tools with server-side authorization, RAG with citations on an in-memory store
and on Postgres with pgvector, advanced retrieval, caching and cost control, and testing chains
without a model provider.

Everything runs **offline**. No API key, no network. The lessons use LangChain's own fakes
(`GenericFakeChatModel`, `FakeListChatModel`, `DeterministicFakeEmbedding`) where they fit, and
small deterministic stand-ins in [`lc_fakes/`](lc_fakes) where they do not. Each stand-in is
labelled as one, and each lesson README shows where a real provider plugs in. Because the
stand-ins are deterministic, every demo prints the same output on every run, and the regression
suite pins those outputs.

Spring AI basics live in [`../../spring/spring-ai`](../../spring/spring-ai), and LangGraph agents
live in [`../agents`](../agents). This section stays on LangChain itself.

## Lessons

| Lesson | What it teaches | Tests (unit / integration / regression) |
|---|---|---|
| [01-models-and-messages](01-models-and-messages/README.md) | Message types and content blocks, safe history trimming, `stream` / `astream` / `astream_events`, merging chunks, `batch` with `max_concurrency` and `return_exceptions`, callbacks with tags and metadata | `unit/test_01_models_and_messages.py` (25) / `integration/test_pipeline.py` / golden demo + trim bugs |
| [02-prompts-and-lcel](02-prompts-and-lcel/README.md) | Chat prompt templates, partials, f-string vs mustache, few-shot, LCEL pipes, `RunnableParallel`, `RunnablePassthrough.assign`, routing and `RunnableBranch`, `with_retry`, `with_fallbacks`, `configurable_alternatives`, `RunnableConfig` | `unit/test_02_prompts_and_lcel.py` (19) / `integration/test_pipeline.py` / golden demo + prompts |
| [03-structured-output](03-structured-output/README.md) | `with_structured_output` on a Pydantic schema, `include_raw`, `PydanticOutputParser` and format instructions, streaming partial JSON, a bounded validate-and-repair loop | `unit/test_03_structured_output.py` (12) / `integration/test_pipeline.py` / golden demo + prompts |
| [04-tools](04-tools/README.md) | `@tool` with typed and documented args, `args_schema`, `InjectedToolArg` for identity, `content_and_artifact`, `bind_tools`, executing tool calls, tool errors fed back to the model, a bounded tool loop | `unit/test_04_tools.py` (16) / `integration/test_pipeline.py` / golden demo + injected-arg bug |
| [05-rag](05-rag/README.md) | A custom lazy loader, recursive and token-aware splitters, embeddings, `InMemoryVectorStore`, `PGVectorStore` from langchain-postgres, retrievers, metadata filters, a cited-answer chain that checks its own citations | `unit/test_05_rag.py` (21) / `integration/test_pgvector.py` (11) / golden demo + prompts |
| [06-advanced-retrieval](06-advanced-retrieval/README.md) | Multi-query retrieval, a deterministic reranker as a `BaseDocumentCompressor`, parent-document retrieval, hybrid BM25 plus vector with reciprocal rank fusion, MMR against near duplicates | `unit/test_06_advanced_retrieval.py` (16) / both integration files / golden demo + reranker bug |
| [07-caching-and-cost](07-caching-and-cost/README.md) | `InMemoryCache` and `set_llm_cache`, per-model caches, `usage_metadata` and the usage callback, billable tokens vs served tokens, `InMemoryRateLimiter` on a virtual clock, a cost budget that refuses calls before they happen | `unit/test_07_caching_and_cost.py` (22) / `integration/test_pipeline.py` / golden demo + cost bugs |
| [08-testing-chains](08-testing-chains/README.md) | Choosing a fake model, asserting run trees through callbacks, golden files with an explicit update flag, prompt snapshots, a small offline evaluation with a quality floor | `unit/test_08_testing_chains.py` (15) / `integration/test_pipeline.py` / golden demo + evaluation report |

Test counts: **146 unit**, **20 integration** (9 lesson-chaining tests in `test_pipeline.py`,
11 Postgres tests in `test_pgvector.py`), **41 regression** (8 golden demo outputs, golden
prompts, golden evaluation report, a determinism check, 30 named bug regressions).

## Versions

| Component | Version |
|---|---|
| Python | 3.12 (CI) and 3.13 (written on) |
| langchain | 1.7.0 |
| langchain-core | 1.9.5 |
| langchain-text-splitters | 1.2.0 |
| langchain-postgres | 0.0.19 (pulls SQLAlchemy 2.1, asyncpg, pgvector 0.3.6, numpy) |
| psycopg[binary] | 3.3.10 |
| pydantic | 2.14.4 |
| pytest / pytest-asyncio | 9.2.0 / 1.5.0 |
| Postgres / pgvector (integration only) | 16 / 0.6 or newer |

`langchain-community` is not used. The retrievers that used to live in `langchain`
(multi-query, ensemble, BM25) moved out in 1.x, so lesson 06 builds them from `langchain-core`
base classes, which is also the clearest way to see how they work.

## Layout

```
ai/langchain/
├── Makefile             test-unit / test-integration / test-regression / test / run-all / run / golden / clean
├── pytest.ini           markers, --strict-markers, every lesson folder on the path
├── requirements.txt     pinned versions
├── data/handbook/       eight short fictional handbook pages, the corpus for lessons 05 to 08
├── lc_fakes/            shared offline stand-ins (not a lesson)
├── 01-models-and-messages/   README.md + lc_models/
├── 02-prompts-and-lcel/      README.md + lc_lcel/
├── 03-structured-output/     README.md + lc_structured/
├── 04-tools/                 README.md + lc_tools/
├── 05-rag/                   README.md + lc_rag/ (demo.py and pg_demo.py)
├── 06-advanced-retrieval/    README.md + lc_retrieval/
├── 07-caching-and-cost/      README.md + lc_cost/
├── 08-testing-chains/        README.md + lc_testing/
└── tests/
    ├── unit/            one lesson at a time
    ├── integration/     lessons chained together, and the pgvector path
    └── regression/      golden/*.json and named bug regressions
```

Every lesson is a package inside its numbered folder, so later lessons import earlier ones
(`lc_retrieval` builds on `lc_rag`, `lc_testing` evaluates both). The Makefile and `pytest.ini`
put the section root and every lesson folder on `PYTHONPATH`.

## The offline stand-ins

| Stand-in | Why LangChain's own fake is not enough |
|---|---|
| `ToolCallingFakeChatModel` | `GenericFakeChatModel` has no `bind_tools`, so `with_structured_output` raises `NotImplementedError`. This subclass formats tools with `convert_to_openai_tool`, exactly as provider integrations do, and keeps the scripted replies. |
| `RuleChatModel` | Scripts are order-dependent: they break under concurrency and cannot answer an evaluation set. This model calls a plain function with the messages, fills `usage_metadata` and `model_name` like a provider, streams word chunks, and records calls and peak concurrency. |
| `KeywordEmbeddings` | `DeterministicFakeEmbedding` hashes the whole text, so similar texts are not close. This one is a hashed bag of stemmed content words, so retrieval quality is real enough to evaluate. It is used beside `DeterministicFakeEmbedding` in lesson 05 to show the difference. |
| `grounded_answer_responder` | Answers a RAG prompt by picking the context sentence with the most word overlap, cites its chunk id, and abstains when nothing overlaps enough. Good enough to test citation checking and evaluation, honest about being a stand-in. |

## How to run

```bash
cd ai/langchain
python3 -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt

make test-unit
make test-regression
PGVECTOR_URL=postgresql://postgres:postgres@localhost:5432/ai make test-integration
make run-all             # every demo, about two seconds in total
make run L=05            # one lesson
make golden              # GOLDEN_UPDATE=1: rewrite golden files, then review the diff
make clean
```

Inside an activated venv use `make ... PYTHON=python` if `python3` is not the venv's Python.

The Postgres tests in `test_pgvector.py` and `lc_rag.pg_demo` skip when `PGVECTOR_URL` is unset.
The other integration tests always run. Any Postgres 16 with the `vector` extension works, for
example the `pgvector/pgvector:pg16` image. The tests create tables named
`langchain_test_<random>` and drop them afterwards; the demo uses `langchain_rag_demo_<random>`.
A plain `postgresql://` or `postgres://` URL is fine: the code switches it to the async
`postgresql+psycopg://` driver.

## CI

```bash
python -m venv .venv && . .venv/bin/activate
pip install -r ai/langchain/requirements.txt
export PGVECTOR_URL=postgresql://postgres:postgres@localhost:5432/ai   # pgvector/pgvector:pg16 service, POSTGRES_DB=ai
make -C ai/langchain test-unit test-integration test-regression run-all PYTHON=python
```

No apt packages are needed: `psycopg[binary]` ships its own libpq. `PGEngine` runs
`CREATE EXTENSION IF NOT EXISTS vector` when it creates a table, which works as the `postgres`
superuser; with a less privileged user, create the extension once beforehand.
