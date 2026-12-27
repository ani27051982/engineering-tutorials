# Spring AI 2.x: the library assistant (offline)

Author: Animesh Kumar Dubey

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/spring--spring-ai-spring-ai-2.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/spring.yml)

The same small Spring Boot app as [`../spring-ai-1`](../spring-ai-1/README.md), a **library
assistant** for a catalogue of eight classic books, ported to **Spring AI 2.1 on Spring Boot 4.2**.
Every class has the same name and the same job in both folders, so `diff -r` between them shows the
upgrade line by line. On top of the 1.x feature set (`ChatClient`, prompt templates, structured
output, advisors, tool calling, embeddings, ETL, RAG, evaluation) this module shows what 2.x
changed: the **`ToolCallingAdvisor`**, **session memory**, **immutable options**, **Jackson 3**,
**finish-reason categories**, and the Boot 4 test stack (`RestTestClient`).

Everything runs **offline**. The app ships a deterministic fake `ChatModel` and `EmbeddingModel`
(package `fake`), so `mvn spring-boot:run` and all tests work without an API key, without network
access and with exactly the same answers every time.

## Versions

| Component | Version |
|---|---|
| Spring AI | 2.1.0 (latest GA on Maven Central) |
| Spring Boot | 4.2.0 (the version Spring AI 2.1.0 is built against) |
| Spring Framework | 7.1.x (managed by Boot) |
| Jackson | 3.1.x, `tools.jackson.*` (managed by Boot; annotations stay `com.fasterxml.jackson.annotation`) |
| JUnit | Jupiter 6.1 (managed by Boot) |
| Java | 21 (`.java-version`; Boot 4 needs 17+) |

No model provider starter is on the classpath. See "Using a real model" below.

## Features

| Feature | Since | Package | Tests |
|---|---|---|---|
| Offline fake `ChatModel` / `EmbeddingModel` (2.x contract: one round trip, immutable options) | (tutorial) | `fake` | `unit/FakeModelsTest`, `unit/LibraryReplyRulesTest` |
| `ChatClient` fluent API, system/user messages, options **builder**, streaming | 1.0, options builder 2.0 | `chatclient` | `unit/ChatClientAndPromptTest` |
| `FinishReasonCategory` (portable finish reasons) | **2.1** | `chatclient` | `unit/ChatClientAndPromptTest.finishReasonIsMappedToAPortableCategory` |
| Prompt templates, custom delimiters (`StTemplateRenderer`) | 1.0 | `prompt` | `unit/ChatClientAndPromptTest`, `regression/GoldenArtifactsTest` |
| Structured output (`entity()`, `BeanOutputConverter` via `JsonSchemaGenerator`) | 1.0, schema generator 2.0 | `structured` | `unit/StructuredOutputsTest`, `regression/GoldenArtifactsTest` |
| Advisors: `SafeGuardAdvisor`, `SimpleLoggerAdvisor`, custom `BaseAdvisor` / `CallAdvisor` | 1.0 | `advisor` | `unit/AdvisorAndMemoryTest`, `regression/BehaviourRegressionTest` |
| **Session memory** (`SessionAdvisors`, `SessionService`, `InMemorySessionRepository`) | **2.1** | `memory` | `unit/AdvisorAndMemoryTest`, `regression/BehaviourRegressionTest`, `integration/*` |
| Tool calling: `@Tool`, `ToolContext`, `returnDirect`, `FunctionToolCallback`, **`ToolCallingAdvisor`**, per-request opt-out, user-controlled loop | 1.0, advisor **2.0** | `tools` | `unit/ToolCallingTest`, `unit/FakeModelsTest`, `regression/BehaviourRegressionTest` |
| Embeddings and cosine similarity | 1.0 | `embedding` | `unit/RetrievalTest`, `regression/GoldenArtifactsTest` |
| ETL: `TextReader`, `JsonReader`, `TokenTextSplitter`, `KeywordMetadataEnricher` | 1.0 | `etl` | `unit/RetrievalTest`, `regression/GoldenArtifactsTest` |
| RAG: `SimpleVectorStore`, `QuestionAnswerAdvisor` (new artifact), `RetrievalAugmentationAdvisor`, filters | 1.0, artifact renamed 2.0 | `rag` | `unit/RetrievalTest`, `integration/*`, `regression/*` |
| Evaluation: `RelevancyEvaluator`, `FactCheckingEvaluator` | 1.0 | `evaluation` | `unit/RetrievalTest` |
| REST API + validation + RFC 9457 problem details, tested with `RestTestClient` | Boot 4 / Framework 7 | `web` | `unit/AssistantControllerTest`, `integration/AssistantApiIntegrationTest`, `regression/GoldenHttpResponsesTest` |

All packages live under `src/main/java/com/tutorials/springai2/`.

## The fake models (read this first)

**What.** `FakeChatModel` implements `ChatModel` with an ordered list of `ReplyRule`s
(`LibraryReplyRules`). Each rule recognises one kind of prompt Spring AI produces (evaluator
templates, format instructions, RAG context, tool results, ...) and answers like a well-behaved
LLM. `FakeEmbeddingModel` hashes content words into 256 buckets ("hashed bag of words").

**Spring AI 2.x detail.** The 1.x fake ran the tool loop itself, as every 1.x provider did. The 2.x
fake does what every 2.x provider does: **one round trip**. If a tool is needed it returns the tool
call with finish reason `TOOL_CALLS` and stops; `ChatClient`'s `ToolCallingAdvisor` runs the tool and
calls again. It also follows the 2.x options contract:

```java
@Override
public ChatOptions getOptions() {          // 2.0 name; getDefaultOptions() is deprecated for removal
    return options;                        // immutable, so it can be shared (1.x returned a copy())
}

@Override
public ChatResponse call(Prompt prompt) {
    // 2.x "replace, don't merge": the prompt's options win as a whole (ChatClient does the merging)
    ChatOptions effective = prompt.getOptions() != null ? prompt.getOptions() : this.options;
    return generate(new Prompt(prompt.getInstructions(), effective));
}
```

**When to use.** Any test that must not depend on a real model; demos; offline development.
**Common mistakes.** Writing a 2.x fake that still loops over tools (you would hide the advisor and
run tools twice); returning a non-`ToolCallingChatOptions` from `getOptions()` (ChatClient then has
nowhere to put the tools).

## ChatClient (`chatclient`)

**What.** The fluent API on top of `ChatModel`; Boot auto-configures a prototype `ChatClient.Builder`.

```java
ChatResponse full = plain.prompt().user(q)
        .options(ChatOptions.builder().temperature(0.2).maxTokens(200)) // 2.x: a BUILDER, not build()
        .call().chatResponse();
FinishReasonCategory why = full.getResult().getMetadata().getFinishReasonCategory(); // 2.1
```

**What changed in 2.x.** `options(...)` takes a `ChatOptions.Builder`: ChatClient starts from
`chatModel.getOptions().mutate()` and combines your builder into it, so you only set what differs.
Options are immutable (no setters, no `copy()`): use `mutate()`. 2.0 stopped setting a default
temperature of 0.7; the provider's own default applies. 2.1 adds `FinishReasonCategory`
(`COMPLETED`, `TRUNCATED`, `TOOL_CALL`, `FILTERED`, ...) so you can detect truncation without
comparing `"length"`, `"max_tokens"` and `"MAX_TOKENS"` yourself.
**When.** Always, unless you need raw provider access. **Common mistakes.** Passing built options to
`options(...)` (does not compile in 2.x); mutating a shared builder instead of `clone()`.

## Prompt templates (`prompt`)

Unchanged from 1.x: `PromptTemplate` with `StTemplateRenderer`, custom delimiters for prompts that
contain JSON braces (`<genre>` instead of `{genre}`).

```java
PromptTemplate.builder()
        .renderer(StTemplateRenderer.builder().startDelimiterToken('<').endDelimiterToken('>').build())
        .template("Recommend a <genre> book. Reply like {\"title\": \"...\"}.")
        .variables(Map.of("genre", genre)).build().render();
```

**Common mistakes.** Literal `{` with default delimiters; untrusted input pasted into prompts.

## Structured output (`structured`)

**What.** `entity(Class)`, `entity(ParameterizedTypeReference)`, `responseEntity(...)`, converters.

```java
BookRecommendation rec = chatClient.prompt().user("Recommend a fantasy book").call().entity(BookRecommendation.class);
```

**What changed in 2.x.** `BeanOutputConverter` delegates to `JsonSchemaGenerator`: numbers get
OpenAPI `format` hints (our `year` is now `"format": "int32"`, visible in the golden
`schema-book-recommendation.json`, the only difference from spring-ai-1's), `@JsonProperty(required =
false)` fields leave `required`, and `postProcessSchema(JsonNode)` was replaced by overriding
`generateSchema()`. Parsing uses Jackson 3. Since 2.1, `entity(...)` throws
`ContentFilteredException` for a filtered answer.
**Common mistakes.** No `@JsonPropertyDescription`; not handling conversion errors.

## Advisors (`advisor`)

Same API as 1.1 (`BaseAdvisor`, `CallAdvisor`, `StreamAdvisor`, immutable requests built with
`mutate()`). What changed is **who else is in the chain**: `ToolCallingAdvisor`
(`HIGHEST_PRECEDENCE + 300`) is added automatically, and memory moved to
`HIGHEST_PRECEDENCE + 200` (`DEFAULT_CHAT_MEMORY_PRECEDENCE_ORDER`). Advisors with a higher order than
300 run **inside** the tool loop, once per model call; lower orders run once per request.

```java
public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
    ChatClientResponse response = chain.nextCall(request);
    int tokens = response.chatResponse().getMetadata().getUsage().getTotalTokens();
    return response.mutate().context(TOTAL_TOKENS, totals.merge(tenant, (long) tokens, Long::sum)).build();
}
```

**Common mistakes.** Registering your own `ToolCallingAdvisor` and expecting the automatic one to run
as well: any advisor implementing `ToolAdvisor` disables auto-registration, so yours is the only loop
(`BehaviourRegressionTest.ownToolCallingAdvisorReplacesTheAutomaticOne`); wrong `getOrder()`.

## Session memory (`memory`)

**What.** New in 2.1, replacing `ChatMemory`/`MessageChatMemoryAdvisor` (deprecated for removal in
3.0). A `SessionService` stores each conversation as an append-only event log; the prompt is a view of
it. `SessionAdvisors.builder(sessionService).build()` returns two advisors (`SessionTurnAdvisor` and
`SessionMemoryAdvisor`).

```java
ChatClient chatClient = builder.defaultAdvisors(SessionAdvisors.builder(sessionService)
        .compaction(new TurnCountTrigger(10), WindowCompactionStrategy.builder().lastTurns(10).build())
        .build()).build();
chatClient.prompt().user(message).advisors(SessionAdvisors.session(conversationId)).call().content();
sessionService.getActiveMessages(conversationId);   // was chatMemory.get(id)
sessionService.delete(conversationId);              // was chatMemory.clear(id)
```

```java
@Bean // the auto-configuration builds the SessionService when exactly one repository exists
public SessionRepository sessionRepository() { return InMemorySessionRepository.builder().build(); }
```

**Why.** History is never overwritten; windows and compaction never split a turn; tool calls and tool
results are remembered (`BehaviourRegressionTest.sessionMemoryKeepsToolCallsAndToolResults`). **When.**
Any multi-turn chat on 2.1+. For a database use `spring-ai-starter-model-session-jdbc` (PostgreSQL,
MySQL, MariaDB, SQL Server, H2). **Common mistakes.** No compaction: there is no default window (1.x
kept 20 messages), so every turn since the start is sent and paid for again; expecting `time-to-live` to
delete anything (expired sessions stay readable until you call `deleteExpiredSessions(...)`); taking the
conversation id from the URL without checking whose it is (this demo has no login, so anybody who knows
an id can read that conversation); forgetting the session id (fails with `IllegalStateException: No
session ID found...`, pinned by `sessionAdvisorsRequireASessionId`); expecting old
`SPRING_AI_CHAT_MEMORY` rows to show up (the stores do not share tables); storing system messages
(rejected unless `spring.ai.session.allow-system-messages=true`).

## Tool calling (`tools`)

**What.** `@Tool` methods and `ToolCallback`s the model can ask the app to run; `ToolContext` for
data the model must not see; `returnDirect` for answers that need no rewording.

```java
chatClient.prompt().user(question)
        .tools(libraryTools, LateFeeCalculator.toolCallback())    // 2.x: one method for both kinds
        .toolContext(Map.of(LibraryTools.MEMBER_ID, memberId))
        .call().content();

chatClient.prompt().user(question).tools(libraryTools)
        .advisors(AdvisorParams.toolCallingAdvisorAutoRegister(false)) // raw tool call, nothing runs
        .call().chatResponse();
```

**What changed in 2.x.** The loop moved from the `ChatModel` into the auto-registered
`ToolCallingAdvisor`. `internalToolExecutionEnabled`, `ToolExecutionEligibilityPredicate`,
`tools(Consumer<ToolSpec>)`, `toolNames()` and bean-name function resolution are gone;
`toolCallbacks(...)` on the request spec is deprecated. A user-controlled loop needs no flag any more:
call the `ChatModel`, check `response.hasToolCalls()`, run `toolCallingManager.executeToolCalls(...)`
(`ToolCallingService.userControlledLoop`). Switch the advisor off globally with
`spring.ai.chat.client.tool-calling.enabled=false`.
**Common mistakes.** Expecting `chatModel.call(...)` to run tools (it never does in 2.x); vague tool
descriptions; trusting arguments (every title contains `""`, so a blank title used to reserve the first
book here); a loop of your own that forgets the tool context or `returnDirect`. A model that never stops
asking is cut off by the `ToolCallingManager` after 40 calls per tool or 150 in total
(`spring.ai.tools.limits.*`).

## Embeddings (`embedding`), ETL (`etl`), RAG (`rag`), Evaluation (`evaluation`)

The code is the same as in spring-ai-1 (see its README for the walkthrough), and the golden
retrieval files are byte-identical between the two modules. One dependency change: `QuestionAnswerAdvisor`
now lives in `spring-ai-vector-store-advisor` (was `spring-ai-advisors-vector-store`).

```java
QuestionAnswerAdvisor.builder(vectorStore)
        .searchRequest(SearchRequest.builder().topK(3).similarityThreshold(0.1)
                .filterExpression(new FilterExpressionBuilder().eq("type", "policy").build()).build())
        .build();
```

**Common mistakes.** No similarity threshold; random document ids (duplicates on re-ingestion);
judging a model with itself as the evaluator.

## How to run

```bash
make test               # unit + integration + regression (JDK 21)
make test-unit          # plain objects, standalone MockMvc
make test-integration   # @SpringBootTest on a random port + RestTestClient (real HTTP)
make test-regression    # golden JSON/text + named behaviour tests
make golden             # rewrite tests/regression/golden/* after an intended change
make run                # mvn spring-boot:run on http://localhost:8080 (offline fake models)

curl -s localhost:8080/api/assistant/ask -H 'Content-Type: application/json' -d '{"question":"hello"}'
curl -s localhost:8080/api/assistant/chat/me -H 'Content-Type: application/json' -d '{"message":"My name is Ada"}'
curl -s localhost:8080/api/assistant/tools -H 'Content-Type: application/json' -d '{"question":"Is Dune available?","memberId":"M-1"}'
```

### Using a real model

Add a provider starter (for example `org.springframework.ai:spring-ai-starter-model-openai`), set
`spring.ai.openai.api-key`, and run with a profile other than `offline`. Note the flattened 2.x keys:
`spring.ai.openai.chat.model` (1.x: `spring.ai.openai.chat.options.model`, still accepted but
deprecated). Keep the tests on the offline profile.

## Upgrading from the previous major (1.x to 2.x)

Per the official [2.0](https://docs.spring.io/spring-ai/reference/2.0/upgrade-notes.html) and
[2.1](https://docs.spring.io/spring-ai/reference/2.1/upgrade-notes.html) upgrade notes, and what this
port needed:

* **Platform.** Spring Boot 4 / Framework 7 / Jackson 3 (`tools.jackson.*`, unchecked
  `JacksonException`, `JsonMapper.builder()`), JSpecify nullness annotations. Boot 4 split starters:
  `spring-boot-starter-webmvc` and `spring-boot-starter-webmvc-test` replace `-web`/`-test`;
  `TestRestTemplate` moved to `spring-boot-resttestclient` (this module uses `RestTestClient`).
* **Tool calling.** Loop moved to `ToolCallingAdvisor` (auto-registered); `internalToolExecutionEnabled`,
  `ToolExecutionEligibilityPredicate` (now `ToolExecutionEligibilityChecker`), `ToolSpec`,
  `toolNames()` and `ToolContext.TOOL_CALL_HISTORY` removed; `tools(Object...)` takes callbacks too.
* **Options.** Immutable, setters/`copy()`/`fromOptions` removed, use `mutate()`; `getOptions()`
  replaces `getDefaultOptions()`; prompt options replace model options; `ChatClient.options(...)`
  takes a builder; no default temperature; `.options` dropped from property keys; `N(int)` is `n(int)`.
* **Memory.** 2.0: conversation id still required, `PromptChatMemoryAdvisor` removed, memory order
  `+200`. 2.1: `ChatMemory` family deprecated for removal in favour of session memory (this module).
* **Artifacts.** `spring-ai-advisors-vector-store` became `spring-ai-vector-store-advisor`; Azure OpenAI
  and OpenAI SDK modules folded into `spring-ai-openai`; Anthropic and OpenAI use the official Java SDKs.
* **JSON helpers.** `JsonParser` deprecated, `ModelOptionsUtils` JSON methods removed: use `JsonHelper`,
  `JacksonUtils`, `JsonSchemaUtils`.
* **Observed in this port.** The problem-detail body lost `"type": "about:blank"` and `"instance"`
  (golden `http-problem-blank-question.json`), and the bean schema gained `"format": "int32"`.

Author: Animesh Kumar Dubey
