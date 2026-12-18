# LangChain4j 1.25: from one chat call to agents, MCP and guardrails (offline)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/ai--langchain4j.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/ai.yml)

Author: Animesh Kumar Dubey

Nine lessons on [LangChain4j](https://github.com/langchain4j/langchain4j), the Java library for LLM
applications, built around one small fictional bicycle shop, **Spoke & Chain**. Every lesson is a
plain Java package with a runnable `main`, a lesson README under [`docs/`](docs), unit tests, and a
place in the integration and regression suites.

Everything runs **offline**. No model provider is on the classpath: the lessons run against
deterministic stand-in models in `com.tutorials.langchain4j.fakes`, so every demo and every test
gives the same answer on every machine, with no API key and no network. The Postgres integration
tests use a real pgvector database when `PGVECTOR_URL` is set.

Spring AI covers similar ground in [`spring/spring-ai`](../../spring/spring-ai). This section is
about the LangChain4j way: AI services generated from interfaces, the `RetrievalAugmentor` pipeline,
the `langchain4j-agentic` workflows, the MCP client, and guardrails.

## Lessons

| Lesson | What it teaches | Tests |
|---|---|---|
| [01-chat-and-streaming](docs/01-chat-and-streaming/README.md) | `ChatModel` and `StreamingChatModel` 1.x: `ChatRequest`, default versus per-request parameters, finish reasons, token usage, listeners, cancelling a stream | `unit/ChatAndStreamingTest`, `regression/GoldenArtifactsTest`, `regression/DemoTranscriptsTest` |
| [02-ai-services](docs/02-ai-services/README.md) | `AiServices`: system and user message templates, `@V`, `{{it}}`, `-parameters`, prompts from resources, `Result<T>`, `TokenStream` | `unit/AiServicesTest`, `integration/CombinedAssistantIntegrationTest` |
| [03-structured-output](docs/03-structured-output/README.md) | Records, enums, lists and `boolean` as return types; JSON schema `ResponseFormat` versus text format instructions, and where each breaks | `unit/StructuredOutputTest`, `regression/NamedRegressionTest`, `regression/GoldenArtifactsTest` |
| [04-tools](docs/04-tools/README.md) | `@Tool` and `@P`, parallel and sequential tool calls, tool error handlers, hallucinated tool names, `maxToolCallingRoundTrips`, `ReturnBehavior.IMMEDIATE`, a hand-written tool loop | `unit/ToolsTest`, `integration/CombinedAssistantIntegrationTest`, `regression/NamedRegressionTest` |
| [05-chat-memory](docs/05-chat-memory/README.md) | `MessageWindowChatMemory`, `TokenWindowChatMemory`, `@MemoryId`, custom `ChatMemoryStore` in a map and in Postgres (JSONB) | `unit/ChatMemoryTest`, `integration/JdbcChatMemoryIntegrationTest` |
| [06-rag](docs/06-rag/README.md) | Loaders, recursive splitter, `EmbeddingStoreIngestor`, `InMemoryEmbeddingStore` and `PgVectorEmbeddingStore`, `EmbeddingStoreContentRetriever`, cited answers | `unit/RagTest`, `integration/PgVectorRagIntegrationTest`, `regression/GoldenArtifactsTest` |
| [07-advanced-rag](docs/07-advanced-rag/README.md) | `DefaultRetrievalAugmentor` stages: compressing and expanding query transformers, routing to several retrievers, re-ranking and aggregation | `unit/AdvancedRagTest`, `integration/PgVectorRagIntegrationTest`, `regression/GoldenArtifactsTest` |
| [08-agents-and-mcp](docs/08-agents-and-mcp/README.md) | `langchain4j-agentic` sequential and supervisor workflows with AI and Java agents; an MCP client over stdio to a child-process server; MCP tools inside agents | `unit/AgentsTest`, `unit/TinyMcpServerTest`, `integration/McpStdioIntegrationTest` |
| [09-guardrails](docs/09-guardrails/README.md) | Input and output guardrails: blocked, rewritten, reprompted and retried outcomes, attempt budgets, and what lands in chat memory | `unit/GuardrailsTest`, `regression/NamedRegressionTest`, `regression/GoldenArtifactsTest` |

Code lives in `src/main/java/com/tutorials/langchain4j/lessonNN_*`, one package per lesson, plus:

| Package or folder | Role |
|---|---|
| `fakes` | Stand-in models (chat, streaming, embedding, scoring) and a token estimator. Read [docs/fakes.md](docs/fakes.md) first. |
| `support` | `PostgresUrl`, the `PGVECTOR_URL` parser. |
| `src/main/resources/kb` | The shop's knowledge base (fictional policies and catalog). |
| `tests/mcpserver` | `TinyMcpServer`, the MCP server lesson 08 starts as a child process. |
| `tests/{unit,integration,regression}` | The three suites, selected by JUnit tag. |
| `tests/regression/golden` | Expected outputs for the regression suite. |

## Versions

| Component | Version |
|---|---|
| Java | 21 (`.java-version`) |
| Maven | 3.9.x (tested with 3.9.11) |
| `dev.langchain4j:langchain4j-bom` | 1.25.0 (pins every module below) |
| `langchain4j`, `langchain4j-core` | 1.25.0 |
| `langchain4j-agentic`, `langchain4j-mcp`, `langchain4j-pgvector` | 1.25.0-beta35 (beta modules) |
| `com.pgvector:pgvector` | 0.1.6 (transitive) |
| `org.postgresql:postgresql` | 42.7.15 |
| Jackson | 2.23.0 (transitive; LangChain4j 1.x uses Jackson 2) |
| JUnit Jupiter | 5.14.5 (`junit-bom`) |
| AssertJ | 3.27.7 |
| maven-compiler-plugin / surefire / dependency | 3.16.0 / 3.5.6 / 3.11.0 |
| PostgreSQL + pgvector (integration tests) | 16 + 0.6 here; any pgvector image in CI |

No `langchain4j-embeddings` (ONNX) model is used: the hashed bag-of-words stand-in is deterministic,
small and fast. There is no SLF4J binding on purpose, so the JVM prints the SLF4J "no providers"
notice once on stderr; it is harmless.

## How to run

```bash
cd ai/langchain4j
make run-all            # every lesson's main, in order
make test-unit          # one lesson at a time, no external services
make test-integration   # lessons together, MCP child process, Postgres when PGVECTOR_URL is set
make test-regression    # golden files and named regressions
make test               # all three suites
make golden             # rewrite tests/regression/golden/* after an intended change, then review the diff
make clean
```

One lesson on its own (after `make run-all` has compiled everything once):

```bash
java -cp "target/classes:target/test-classes:$(cat target/classpath.txt)" \
  com.tutorials.langchain4j.lesson06_rag.RagDemo
```

Postgres tests read `PGVECTOR_URL` and skip only when it is unset:

```bash
export PGVECTOR_URL=postgresql://postgres@127.0.0.1:5433/ai          # local, trust auth
export PGVECTOR_URL=postgresql://postgres:postgres@localhost:5432/ai  # CI service container
```

They create tables named `langchain4j_<purpose>_<random>` and drop them afterwards. The pgvector
store runs `CREATE EXTENSION IF NOT EXISTS vector`, so the user needs the right to do that (the
`postgres` superuser in the pgvector image has it).

## CI

```bash
# services: pgvector/pgvector:pg16 with POSTGRES_PASSWORD=postgres, POSTGRES_DB=ai, port 5432
# setup:    Temurin (or any) JDK 21 and Maven 3.9; no apt packages needed
export PGVECTOR_URL=postgresql://postgres:postgres@localhost:5432/ai
make -C ai/langchain4j test
make -C ai/langchain4j run-all
```

## Using a real model

Add one provider module from the same BOM (for example `langchain4j-open-ai`,
`langchain4j-anthropic` or `langchain4j-ollama`) and pass its `ChatModel` wherever a lesson passes a
fake. Nothing else changes: every lesson talks to the `ChatModel`, `StreamingChatModel`,
`EmbeddingModel` and `ScoringModel` interfaces only. Keep the fakes for tests.
