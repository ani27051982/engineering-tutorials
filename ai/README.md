# AI engineering tutorials: agents, MCP, LangChain, LangChain4j and more

Author: Animesh Kumar Dubey

Hands-on lessons for the parts of AI engineering that the rest of this repo does not cover yet.
Spring AI basics (ChatClient, prompts, structured output, advisors, memory, tool calling,
embeddings, RAG and evaluation) are in [`../spring/spring-ai`](../spring/spring-ai/README.md) and
are not repeated here. Vector search inside the databases is in
[`../databases/postgresql/pgvector`](../databases/postgresql/pgvector) and
[`../databases/redis/vectorsearch`](../databases/redis/vectorsearch).

Everything runs **offline**. Every lesson uses its framework's own fake model (LangChain's
`GenericFakeChatModel`, LlamaIndex's `MockLLM`, Pydantic AI's `TestModel`) or a small deterministic
stand-in that is labelled as one, so the demos and all tests need no API key and give the same
output on every run. Each lesson README shows where a real model plugs in.

| Section | Language | Lessons | What it covers |
|---|---|---|---|
| [`agents/`](agents/README.md) | Python, LangGraph | 8 | An agent loop with no framework, ReAct agents, graphs and state, memory and checkpoints, human approval, multi-agent supervisors, plan-execute-reflect, agent safety |
| [`mcp/`](mcp/README.md) | Python, TypeScript, Java | 6 per language, plus Spring AI MCP | Model Context Protocol servers and clients, stdio and Streamable HTTP, sampling, elicitation, progress, security, MCP tools inside an agent |
| [`langchain/`](langchain/README.md) | Python | 8 | Models and messages, prompts and LCEL, structured output, tools, RAG with pgvector, advanced retrieval, caching and cost, testing chains |
| [`langchain4j/`](langchain4j/README.md) | Java 21 | 9 | Chat and streaming, AI Services, structured output, tools, chat memory, RAG with pgvector, advanced RAG, agents and MCP, guardrails |
| [`extras/`](extras/README.md) | Python | 12 | LlamaIndex (ingestion, query engines, retrieval, pgvector), Pydantic AI (typed agents, tools, validation, testing), the Anthropic and OpenAI SDKs (streaming, tool use, prompt caching, batches and retries) |

## Tests

Every project splits its tests the same way as the rest of the repo: **unit** (one lesson alone),
**integration** (lessons working together, real MCP transports and a real Postgres with pgvector)
and **regression** (golden JSON files plus named bug regressions). Golden files change only when
you ask for it (`GOLDEN_UPDATE=1`, `-Dgolden.update=true` or `make golden`).

| Project | Unit | Integration | Regression |
|---|---|---|---|
| agents | 113 | 10 | 18 |
| mcp/python | 110 | 22 | 13 |
| mcp/typescript | 60 | 19 | 19 |
| mcp/java/mcp-sdk | 29 | 10 | 17 |
| mcp/java/spring-ai-mcp | 8 | 5 | 5 |
| langchain | 145 | 20 | 22 |
| langchain4j | 84 | 28 | 41 |
| extras/llamaindex | 55 | 18 | 15 |
| extras/pydantic-ai | 48 | 11 | 15 |
| extras/provider-sdks | 53 | 9 | 13 |
| **Total** | **705** | **152** | **178** |

The [AI workflow](../.github/workflows/ai.yml) runs all of them on every change under `ai/`, with
a `pgvector/pgvector:pg16` service for the pgvector tests. Locally those tests skip unless
`PGVECTOR_URL` is set, for example `postgresql://postgres:postgres@localhost:5432/ai`.

## Versions

| Library | Version |
|---|---|
| LangGraph | 1.3.4 |
| LangChain / langchain-core | 1.7.0 / 1.9.5 |
| MCP SDKs | Python `mcp` 2.3.0, TypeScript 1.32.3, Java 2.2.1 |
| Spring AI (MCP starters) | 2.1.0 on Spring Boot 4.2.0 |
| LangChain4j | 1.25.0 (agentic, MCP and pgvector modules 1.25.0-beta35) |
| LlamaIndex core | 0.14.26 |
| Pydantic AI | 2.82.0 |
| Anthropic / OpenAI Python SDKs | 2.22.0 / 3.73.0 |

Python projects run on 3.12 and 3.13, Java projects on 21, TypeScript on Node 22. Each project's
README lists every pinned dependency and the library bugs it works around.

## Running

```
make -C ai/agents test run-all                 # each Python project: make test PYTHON=<venv>/bin/python
make -C ai/mcp/typescript typecheck test run-all   # after npm ci
make -C ai/mcp/java test run-all
make -C ai/langchain4j test run-all
make -C ai/extras venvs test run-all
```
