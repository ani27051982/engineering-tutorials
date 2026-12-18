# The stand-in models (read this first)

Author: Animesh Kumar Dubey

The package `com.tutorials.langchain4j.fakes` holds **stand-ins written for this tutorial**. They
are not LangChain4j classes and they are not LLMs. They exist so that every lesson runs offline and
gives the same output every time, which is what lets the regression suite pin outputs in golden
files.

They implement the real LangChain4j interfaces at the same extension points a provider module
uses, so the framework code around them (AI services, the tool loop, memory, the RAG pipeline,
agents, guardrails) is the real thing.

| Class | Implements | Behaviour |
|---|---|---|
| `FakeChatModel` | `ChatModel` (overrides `doChat`) | Ordered `Rule`s; the first rule that answers wins, else a fallback text. Returns tool calls and stops, like a real 1.x provider. Honours `maxOutputTokens` (finish reason `LENGTH`) and `stopSequences`. One word counts as one token. Records every `ChatRequest`. |
| `FakeStreamingChatModel` | `StreamingChatModel` (overrides `doChat(request, handler)`) | Wraps a `FakeChatModel` and streams its answer word by word on the calling thread, emits `onCompleteToolCall` for tool calls, and honours `StreamingHandle.cancel()`. |
| `FakeEmbeddingModel` | `EmbeddingModel` (overrides `embedAll`) | Hashed bag of words: each content word goes to one of 512 buckets by `String.hashCode()`, then L2 normalisation. Shared words mean similar vectors; synonyms do not match. |
| `FakeScoringModel` | `ScoringModel` | Share of the query's concepts (with a small synonym table) found in the passage. Used as the re-ranker in lesson 07. |
| `WordTokenCountEstimator` | `TokenCountEstimator` | One token per word plus a per-message overhead, for `TokenWindowChatMemory`. |
| `Rules`, `Requests`, `Words` | helpers | Building rules, reading requests, and the tiny "language understanding" the fakes share. |

## Why the fakes are written this way

- **Real extension points.** In 1.x a provider implements `doChat`; the default `chat(...)` merges
  `defaultRequestParameters()` with the request and notifies listeners first. Lesson 01 shows that
  merge working on the fake exactly as it would on a provider.
- **One round trip.** A real model never runs tools. It answers with `ToolExecutionRequest`s and
  waits for the caller to send the results. `Rules.callTool` only fires on a fresh user turn and only
  when the tool is offered, so a lesson cannot accidentally loop.
- **Deterministic ids.** Tool call ids are `call-<round>-<index>`, never random, so recorded
  conversations and golden files are stable.
- **Embeddings that fail like real ones in one way.** Lexical vectors miss synonyms ("package"
  versus "shipping"). Lesson 07 uses exactly that weakness to show what query expansion buys.
- **Each lesson has its own rules.** For example `RagModel` answers only from the passages the
  content injector put in the prompt and cites them; `AgentsModel` plays the supervisor's planner and
  answers in the JSON shape LangChain4j expects.

## Gotcha found while writing them

`EmbeddingModel` in 1.x has no abstract method left: `embedAll` calls `embed(EmbeddingRequest)`,
which calls `doEmbed`, which calls `embedAll`. A model that overrides none of them compiles and then
fails with a `StackOverflowError` on first use. Override one.

## Swapping in a real model

Every lesson takes the interfaces, not the fakes. Add a provider module from the same BOM and pass
its model instead. Tests should keep the fakes: a real model is neither free nor deterministic.
