# AI extras: LlamaIndex, Pydantic AI and the provider SDKs

Author: Animesh Kumar Dubey

Three independent Python projects that fill the gaps around the main AI sections:
a retrieval framework (LlamaIndex), a typed agent framework (Pydantic AI), and the
official Anthropic and OpenAI SDKs that every framework is built on. Each project has
its own `requirements.txt`, virtual environment, `pytest.ini`, `Makefile`, tests and
README, so it can be copied out and run alone.

Everything runs offline (no API keys, no model calls) against labelled stand-ins.
The one exception is LlamaIndex lesson 04, which uses a real Postgres with pgvector
at `PGVECTOR_URL` and skips when it is not set.

## Projects and lessons

| Project | Lesson | What it teaches | Tests |
|---|---|---|---|
| [llamaindex](llamaindex/README.md) | [01-ingestion-and-chunking](llamaindex/01-ingestion-and-chunking/README.md) | Node parsers, metadata, `IngestionPipeline` with docstore strategies and cache, stable ids | unit, integration, regression |
| | [02-indexes-and-query-engines](llamaindex/02-indexes-and-query-engines/README.md) | `VectorStoreIndex`, retrievers, metadata filters, response modes, streaming, persistence | unit, integration, regression |
| | [03-advanced-retrieval](llamaindex/03-advanced-retrieval/README.md) | Postprocessors, LLM re-ranking, router and sub-question engines | unit, integration, regression |
| | [04-pgvector](llamaindex/04-pgvector/README.md) | `PGVectorStore`, HNSW, JSONB filters, upserts, cleanup | unit, integration (Postgres), regression (Postgres) |
| [pydantic-ai](pydantic-ai/README.md) | [01-typed-agents](pydantic-ai/01-typed-agents/README.md) | `Agent`, output types, `TestModel`, `FunctionModel` | unit, integration, regression |
| | [02-tools-and-dependencies](pydantic-ai/02-tools-and-dependencies/README.md) | Tools with `RunContext`, deps injection, `ModelRetry`, retry budgets, usage limits | unit, integration, regression |
| | [03-structured-output-and-validation](pydantic-ai/03-structured-output-and-validation/README.md) | Output validators, unions, output modes, streaming structured output | unit, integration, regression |
| | [04-testing-agents](pydantic-ai/04-testing-agents/README.md) | `capture_run_messages`, `Agent.override`, transcripts, `FallbackModel` | unit, integration, regression |
| [provider-sdks](provider-sdks/README.md) | [01-messages-and-streaming](provider-sdks/01-messages-and-streaming/README.md) | Messages API and Responses API, streaming events, usage | unit, integration, regression |
| | [02-tool-use](provider-sdks/02-tool-use/README.md) | Hand-written tool loops in both SDKs | unit, integration, regression |
| | [03-prompt-caching](provider-sdks/03-prompt-caching/README.md) | Cache breakpoints, TTLs, cache usage fields, cache busters | unit, integration, regression |
| | [04-batches-and-retries](provider-sdks/04-batches-and-retries/README.md) | Batch APIs, SDK retries and backoff, error classification | unit, integration, regression |

## Versions

| Project | Main packages | Test tooling |
|---|---|---|
| llamaindex | llama-index-core 0.14.26, llama-index-vector-stores-postgres 0.10.0 | pytest 9.2.0 |
| pydantic-ai | pydantic-ai-slim 2.82.0 | pytest 9.2.0 |
| provider-sdks | anthropic 2.22.0, openai 3.73.0 | respx 0.23.1, httpx 0.29.0, pytest 9.2.0 |

Python 3.12 and 3.13. Postgres 16 with pgvector 0.6 for LlamaIndex lesson 04 (the
`pgvector/pgvector:pg16` image works).

## How to run

```bash
cd ai/extras
make venvs VENV_ROOT=$HOME/venvs          # one venv per project: extras-llamaindex, ...
make test VENV_ROOT=$HOME/venvs           # all suites of all three projects
PGVECTOR_URL=postgresql://postgres:postgres@localhost:5432/ai make test VENV_ROOT=$HOME/venvs
make run-all VENV_ROOT=$HOME/venvs
```

Single suites: `make test-unit`, `make test-integration`, `make test-regression`.
Each project folder accepts the same targets with `PYTHON=<venv>/bin/python`.
Golden files are rewritten only with `GOLDEN_UPDATE=1`.
