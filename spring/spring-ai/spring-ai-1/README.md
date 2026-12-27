# Spring AI 1.x: the library assistant (offline)

Author: Animesh Kumar Dubey

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/spring--spring-ai-spring-ai-1.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/spring.yml)

One small Spring Boot app, a **library assistant** for a catalogue of eight classic books, that
uses every headline feature of Spring AI 1.1: the `ChatClient` fluent API, prompt templates,
structured output, advisors, chat memory, tool calling, embeddings, ETL, RAG and evaluation.

Everything runs **offline**. The app ships a deterministic fake `ChatModel` and `EmbeddingModel`
(package `fake`), so `mvn spring-boot:run` and all tests work without an API key, without network
access and with exactly the same answers every time.

## Versions

| Component | Version |
|---|---|
| Spring AI | 1.1.8 (latest 1.1.x patch on Maven Central) |
| Spring Boot | 3.5.16 (the 3.5 line Spring AI 1.1 is built on) |
| Spring Framework | 6.2.x (managed by Boot) |
| Jackson | 2.x (managed by Boot) |
| Java | 21 (`.java-version`; Spring AI 1.x needs 17+) |

No model provider starter is on the classpath. See "Using a real model" below.

## Features

| Feature | Since | Package | Tests |
|---|---|---|---|
| Offline fake `ChatModel` / `EmbeddingModel` | (tutorial) | `fake` | `unit/FakeModelsTest`, `unit/LibraryReplyRulesTest` |
| `ChatClient` fluent API, system/user messages, options, streaming | 1.0 | `chatclient` | `unit/ChatClientAndPromptTest` |
| Prompt templates, custom delimiters (`StTemplateRenderer`) | 1.0 | `prompt` | `unit/ChatClientAndPromptTest`, `regression/GoldenArtifactsTest` |
| Structured output (`entity()`, `BeanOutputConverter`, list/map converters) | 1.0 | `structured` | `unit/StructuredOutputsTest`, `regression/GoldenArtifactsTest` |
| Advisors: `SafeGuardAdvisor`, `SimpleLoggerAdvisor`, custom `BaseAdvisor` / `CallAdvisor` | 1.0 | `advisor` | `unit/AdvisorAndMemoryTest`, `regression/BehaviourRegressionTest` |
| Chat memory (`MessageWindowChatMemory` + `MessageChatMemoryAdvisor`) | 1.0 | `memory` | `unit/AdvisorAndMemoryTest`, `integration/AssistantApiIntegrationTest` |
| Tool calling (`@Tool`, `ToolContext`, `returnDirect`, `FunctionToolCallback`, user-controlled loop) | 1.0 | `tools` | `unit/ToolCallingTest`, `unit/FakeModelsTest` |
| Embeddings and cosine similarity | 1.0 | `embedding` | `unit/RetrievalTest`, `regression/GoldenArtifactsTest` |
| ETL: `TextReader`, `JsonReader`, `TokenTextSplitter`, `KeywordMetadataEnricher` | 1.0 | `etl` | `unit/RetrievalTest`, `regression/GoldenArtifactsTest` |
| RAG: `SimpleVectorStore`, `QuestionAnswerAdvisor`, `RetrievalAugmentationAdvisor`, metadata filters | 1.0 | `rag` | `unit/RetrievalTest`, `integration/*`, `regression/*` |
| Evaluation: `RelevancyEvaluator`, `FactCheckingEvaluator` | 1.0 | `evaluation` | `unit/RetrievalTest` |
| REST API + validation + RFC 9457 problem details | Boot 3 | `web` | `unit/AssistantControllerTest`, `integration/AssistantApiIntegrationTest` |

All packages live under `src/main/java/com/tutorials/springai1/`.

## The fake models (read this first)

**What.** `FakeChatModel` implements `ChatModel` with an ordered list of `ReplyRule`s
(`LibraryReplyRules`). Each rule recognises one kind of prompt that Spring AI produces (evaluator
templates, format instructions, RAG context blocks, tool results, ...) and answers like a
well-behaved LLM. `FakeEmbeddingModel` hashes content words into 256 buckets and normalises the
vector ("hashed bag of words").

**Why.** Tests can assert exact strings, CI needs no secrets, and reading the rules teaches you what
Spring AI really sends to a model. For example, structured output works because the rule parses the
JSON schema that `BeanOutputConverter` appended to the user message and fills it from the catalogue.

```java
@Bean
@Profile("offline") // the default profile, see application.yml
public FakeChatModel chatModel(BookCatalog catalog, ToolCallingManager toolCallingManager) {
    return new FakeChatModel(new LibraryReplyRules(catalog).all(), toolCallingManager);
}
```

**Spring AI 1.x detail.** The fake behaves like a 1.x provider: it merges runtime and default
options, reports usage and a finish reason, streams, and **runs the tool-calling loop itself** (ask
the `ToolCallingManager`, append results, call itself again), just like `OpenAiChatModel` 1.1.

**When to use.** Any test that should not depend on a real model; demos; offline development.
**Common mistakes.** Making a fake so clever that it hides bugs; asserting on wording a real model
will never reproduce (keep real-model checks in separate, opt-in tests with evaluators).

## ChatClient (`chatclient`)

**What.** `ChatClient` is the fluent API on top of `ChatModel`. Boot auto-configures a
prototype-scoped `ChatClient.Builder`; you build one client per use case with defaults.

```java
ChatClient librarian = builder.clone()
        .defaultSystem(s -> s.text("You are a {tone} librarian. Keep answers short.").param("tone", "friendly"))
        .build();
String answer = librarian.prompt().user("hello").call().content();
ChatResponse full = plain.prompt().user(q).options(ChatOptions.builder().temperature(0.2).build()).call().chatResponse();
Flux<String> chunks = plain.prompt().user(q).stream().content();
```

**Why.** One API for every provider; defaults keep system prompts and advisors out of call sites.
**When.** Always, unless you need provider-specific raw access (then use the `ChatModel`).
**Common mistakes.** Sharing one builder and calling `defaultXxx` on it for different clients (use
`clone()`); forgetting that `content()` drops metadata such as token usage (use `chatResponse()`).

## Prompt templates (`prompt`)

**What.** `PromptTemplate` / `SystemPromptTemplate` render `{placeholders}` (StringTemplate syntax),
from strings or `Resource`s such as `classpath:/prompts/recommend.st`.

```java
PromptTemplate.builder()
        .renderer(StTemplateRenderer.builder().startDelimiterToken('<').endDelimiterToken('>').build())
        .template("Recommend a <genre> book. Reply like {\"title\": \"...\"}.")
        .variables(Map.of("genre", genre))
        .build()
        .render();
```

**Why.** Prompts become reviewable files with tests, not string concatenation.
**When.** Any prompt with variables. Switch delimiters when the prompt contains braces (JSON).
**Common mistakes.** Literal `{` in a template with default delimiters (render error); building
prompts from untrusted input without thinking about prompt injection.

## Structured output (`structured`)

**What.** `entity(Class)`, `entity(ParameterizedTypeReference)` and `responseEntity(...)` map the
answer to Java types. The converter appends format instructions (a JSON schema) to the user message
and parses the reply.

```java
BookRecommendation rec = chatClient.prompt().user("Recommend a fantasy book").call().entity(BookRecommendation.class);
List<BookRecommendation> recs = chatClient.prompt().user(q).call().entity(new ParameterizedTypeReference<>() {});
```

**Why.** Downstream code wants objects, not prose. **When.** Any machine-consumed answer.
**Common mistakes.** Records without `@JsonPropertyDescription` (the model guesses field meaning);
catching nothing: models can still return invalid JSON, so handle conversion errors. The schema
the model sees is pinned in `tests/regression/golden/schema-book-recommendation.json`.

## Advisors (`advisor`)

**What.** Interceptors around every model call. `BaseAdvisor` gives you `before`/`after`;
`CallAdvisor` gives you the whole call. Built-ins: `SafeGuardAdvisor` (blocks sensitive words
before the model is called), `SimpleLoggerAdvisor` (DEBUG logging).

```java
public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
    ChatClientResponse response = chain.nextCall(request); // the model runs in here
    int tokens = response.chatResponse().getMetadata().getUsage().getTotalTokens();
    return response.mutate().context(TOTAL_TOKENS, totals.merge(tenant, (long) tokens, Long::sum)).build();
}
```

**Why.** Cross-cutting concerns (memory, RAG, guards, metering) stay out of business code.
**When.** Anything you would otherwise copy into every call site.
**Common mistakes.** Wrong `getOrder()` (lower runs first on the way in); mutating requests instead
of building copies with `mutate()`; blocking I/O in streaming advisors without a scheduler; trusting
`SafeGuardAdvisor` alone: 1.x compares case-sensitively, so `password` does not stop "PassWord" (the
app lists the usual spellings; 2.x ignores case).

## Chat memory (`memory`)

**What.** `ChatMemory` stores messages per conversation; `MessageChatMemoryAdvisor` replays them.

```java
chatClient.prompt().user(message)
        .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
        .call().content();
```

**Why.** Models are stateless; memory is re-sent history. **When.** Multi-turn chat. **Common
mistakes.** Forgetting the conversation id: in 1.1 it is required and missing ids fail
(`BehaviourRegressionTest.memoryAdvisorRequiresAConversationId`); unbounded memory (use a window; the
default keeps the last 20 messages); taking the conversation id from the URL without checking whose it
is (this demo has no login, so anybody who knows an id can read that conversation).

## Tool calling (`tools`)

**What.** `@Tool` methods (and `FunctionToolCallback`s) the model can ask the app to run.
`ToolContext` passes app data (the signed-in member) to tools without showing it to the model.
`returnDirect = true` sends the tool result straight to the caller.

```java
chatClient.prompt().user(question)
        .tools(libraryTools)
        .toolCallbacks(LateFeeCalculator.toolCallback())
        .toolContext(Map.of(LibraryTools.MEMBER_ID, memberId))
        .call().content();
```

**Spring AI 1.x specifics.** The tool loop runs **inside the ChatModel**. Set
`internalToolExecutionEnabled(false)` to get the tool call back and drive the loop yourself with
`ToolCallingManager` (`ToolCallingService.userControlledLoop`). Both were removed in 2.0.
**When.** The model needs live data or must act. **Common mistakes.** Vague descriptions; trusting
arguments (validate them); returning huge objects (the result goes back into the prompt);
`returnDirect` tools returning JSON-quoted strings (see `PlainTextResultConverter`); matching a blank
title with `contains` (every title contains `""`, so the first book would be reserved); a loop of your
own that forgets the tool context, `returnDirect` or an upper limit on rounds.

## Embeddings (`embedding`)

**What.** `EmbeddingModel.embed(text)` gives a `float[]`; cosine similarity compares meanings.
```java
double score = SimpleVectorStore.EmbeddingMath.cosineSimilarity(embed(a), embed(b));
```
**When.** Semantic search, clustering, deduplication. **Common mistakes.** Comparing vectors from
different models; storing vectors without the model name (re-embed everything when it changes).

## ETL (`etl`)

**What.** `DocumentReader` -> `DocumentTransformer`s -> `DocumentWriter`.
```java
List<Document> chunks = TokenTextSplitter.builder().withChunkSize(40).build().apply(new TextReader(policies).get());
KeywordMetadataEnricher.builder(chatModel).keywordCount(3).build().apply(chunks);
vectorStore.accept(chunks);
```
**Why.** Retrieval quality depends on chunking and metadata more than on the model.
**Common mistakes.** Random document ids (re-ingestion duplicates everything; this app assigns
stable ids); chunks that are too large to be precise or too small to be meaningful.

## RAG (`rag`)

**What.** `QuestionAnswerAdvisor` (search + stuff the context) and `RetrievalAugmentationAdvisor`
(modular: retriever, augmenter, ...). Filter expressions restrict the search by metadata.

```java
QuestionAnswerAdvisor.builder(vectorStore)
        .searchRequest(SearchRequest.builder().topK(3).similarityThreshold(0.1)
                .filterExpression(new FilterExpressionBuilder().eq("type", "policy").build()).build())
        .build();
```

**When.** Answers must come from your documents. **Common mistakes.** No similarity threshold (the
model gets irrelevant context and answers anyway); allowing empty context
(`ContextualQueryAugmenter.allowEmptyContext(false)` makes the model decline instead).

## Evaluation (`evaluation`)

**What.** `RelevancyEvaluator` and `FactCheckingEvaluator` use a model as a judge (YES/NO).
**When.** Tests against real models, prompt changes, model upgrades. **Common mistakes.** Using the
same weak model as generator and judge; asserting exact wording instead of evaluation results.

## How to run

```bash
make test               # unit + integration + regression (JDK 21)
make test-unit          # plain objects, standalone MockMvc
make test-integration   # @SpringBootTest, embedded Tomcat on a random port, real HTTP
make test-regression    # golden JSON/text + named behaviour tests
make golden             # rewrite tests/regression/golden/* after an intended change
make run                # mvn spring-boot:run on http://localhost:8080 (offline fake models)

curl -s localhost:8080/api/assistant/ask -H 'Content-Type: application/json' -d '{"question":"hello"}'
curl -s localhost:8080/api/assistant/rag -H 'Content-Type: application/json' -d '{"question":"How long is the loan period?"}'
curl -s localhost:8080/api/assistant/tools -H 'Content-Type: application/json' -d '{"question":"Is Dune available?","memberId":"M-1"}'
curl -s 'localhost:8080/api/books/search?q=white%20whale&topK=2'
```

### Using a real model

Add a provider starter (for example `org.springframework.ai:spring-ai-starter-model-openai`), set
`spring.ai.openai.api-key`, and run with a profile other than `offline`
(`--spring.profiles.active=openai`). The fake beans disappear and Spring AI's auto-configuration
builds the `ChatClient.Builder` from the real model. Keep the tests on the offline profile.

## Upgrading from the previous major

Spring AI 1.0 (May 2025) was the first GA; the 0.8.x/1.0.0-Mx milestones are the "previous major".
The main changes on the way to 1.0/1.1, per the official upgrade notes:

* Artifact ids became `spring-ai-starter-model-*` / `spring-ai-starter-vector-store-*`.
* Advisors were redesigned around `ChatClientRequest`/`ChatClientResponse` with `CallAdvisor` /
  `StreamAdvisor` / `BaseAdvisor` (the `AdvisedRequest` API is gone).
* Chat memory became `ChatMemory` + `ChatMemoryRepository`; the conversation id moved to
  `ChatMemory.CONVERSATION_ID` and is required; `*ChatMemory` storage artifacts were renamed to
  `spring-ai-model-chat-memory-repository-*`.
* `FunctionCallback` was replaced by `ToolCallback` / `@Tool`; `QuestionAnswerAdvisor` moved to
  `spring-ai-advisors-vector-store` and requires `{query}` / `{question_answer_context}` placeholders.
* Template rendering moved to `TemplateRenderer` / `StTemplateRenderer` (custom delimiters).
* 1.1 added e.g. `TextToSpeechModel` naming, `ToolCallAdvisor` (preview of 2.0's tool loop),
  `StructuredOutputValidationAdvisor` and native structured output (`AdvisorParams.ENABLE_NATIVE_STRUCTURED_OUTPUT`).

What changes next, in 2.0, is covered in `../spring-ai-2/README.md` and `../README.md`.
