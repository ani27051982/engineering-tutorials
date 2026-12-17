# Spring AI tutorials: 1.x and 2.x side by side

Author: Animesh Kumar Dubey

Two folders, one per Spring AI major version. Both build the **same app**, a library assistant for a
small book catalogue, with the same package and class names, so you can learn a feature in one
folder and `diff -r spring-ai-1/src spring-ai-2/src` to see exactly what the upgrade changes.

Every test in both folders runs **offline**: each app ships deterministic fake `ChatModel` and
`EmbeddingModel` beans (package `fake`, keyword rules and hashed bag-of-words vectors), so there is
no API key, no provider call and no flaky output. No provider starter is on either classpath.

| Folder | Spring AI | Spring Boot | Framework | Jackson | Java | Tests (unit / integration / regression) |
|---|---|---|---|---|---|---|
| [spring-ai-1](spring-ai-1/README.md) | 1.1.8 | 3.5.16 | 6.2 | 2.x | 21 | 54 / 11 / 22 |
| [spring-ai-2](spring-ai-2/README.md) | 2.1.0 | 4.2.0 | 7.1 | 3.x | 21 | 56 / 11 / 24 |

Run either one with `make test` (JDK 21; see each folder's `.java-version`).

## Feature map

| Feature | Package | 1.x | 2.x |
|---|---|---|---|
| ChatClient fluent API | `chatclient` | `options(ChatOptions)` with built options | `options(ChatOptions.Builder)`; options immutable, `mutate()` |
| Finish reasons | `chatclient` | raw strings (`"stop"`, `"length"`, ...) | `FinishReasonCategory` (2.1) |
| Prompt templates | `prompt` | `PromptTemplate` + `StTemplateRenderer` | unchanged |
| Structured output | `structured` | `BeanOutputConverter` (victools schema) | `JsonSchemaGenerator`: `format` hints, optional fields not required; Jackson 3 |
| Advisors | `advisor` | `CallAdvisor` / `StreamAdvisor` / `BaseAdvisor` | same API; `ToolCallingAdvisor` (+300) and memory (+200) join the chain |
| Conversation memory | `memory` | `ChatMemory` + `MessageChatMemoryAdvisor` | **session memory**: `SessionService` + `SessionAdvisors` (2.1); `ChatMemory` deprecated |
| Tool calling | `tools` | loop **inside each ChatModel**; `internalToolExecutionEnabled(false)` to drive it yourself | loop in the auto-registered **`ToolCallingAdvisor`**; models never run tools |
| Embeddings, ETL, RAG, evaluation | `embedding`, `etl`, `rag`, `evaluation` | `QuestionAnswerAdvisor` in `spring-ai-advisors-vector-store` | same code; artifact `spring-ai-vector-store-advisor` |
| REST layer tests | `web` + tests | `TestRestTemplate` | `RestTestClient` (Framework 7 / Boot 4) |

## What changed from 1.x to 2.x

Summarised from the official upgrade notes
([2.0](https://docs.spring.io/spring-ai/reference/2.0/upgrade-notes.html),
[2.1](https://docs.spring.io/spring-ai/reference/2.1/upgrade-notes.html)); details and code are in
[spring-ai-2/README.md](spring-ai-2/README.md#upgrading-from-the-previous-major-1x-to-2x).

1. **Platform.** Spring Boot 4, Spring Framework 7, Jackson 3 (`tools.jackson.*`), JSpecify nullness.
2. **Tool calling moved out of the models.** `ToolCallingAdvisor` is registered automatically by
   `ChatClient` (opt out per request with `AdvisorParams.toolCallingAdvisorAutoRegister(false)` or
   globally with `spring.ai.chat.client.tool-calling.enabled=false`). Removed: `internalToolExecutionEnabled`,
   `ToolExecutionEligibilityPredicate`, `tools(Consumer<ToolSpec>)`, `toolNames()`,
   `ToolContext.TOOL_CALL_HISTORY`. `tools(Object...)` accepts `@Tool` objects and `ToolCallback`s.
3. **Options are immutable.** No setters, no `copy()`/`fromOptions()`; use `mutate()`.
   `getOptions()` replaces `getDefaultOptions()`. A prompt's options replace the model's options.
   No default temperature any more. Property keys lost `.options`
   (`spring.ai.openai.chat.model`).
4. **Memory.** 2.0 keeps `ChatMemory` (conversation id required, `PromptChatMemoryAdvisor` removed,
   order `HIGHEST_PRECEDENCE + 200`); 2.1 deprecates it for removal in 3.0 in favour of session
   memory, an append-only event log that also keeps tool calls.
5. **Structured output.** Schema generation by `JsonSchemaGenerator`; `postProcessSchema` replaced by
   overriding `generateSchema()`; `entity()` throws `ContentFilteredException` for filtered answers (2.1).
6. **Modules.** `spring-ai-vector-store-advisor` (renamed), OpenAI and Anthropic on the vendors' official
   Java SDKs, Azure OpenAI folded into OpenAI, several stores and providers removed or moved out.
7. **JSON helpers.** `JsonParser` deprecated and `ModelOptionsUtils` JSON methods removed in favour of
   `JsonHelper`, `JacksonUtils` and `JsonSchemaUtils`.

## Which one should I read?

* New project: start with **spring-ai-2** (current GA line, Boot 4).
* Maintaining a Boot 3.x app: read **spring-ai-1**, then the 2.x README's upgrade section before
  moving to Boot 4.
