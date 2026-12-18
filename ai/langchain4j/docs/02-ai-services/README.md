# 02-ai-services

Author: Animesh Kumar Dubey

Code: `src/main/java/com/tutorials/langchain4j/lesson02_aiservices/`
Entry point: `AiServicesDemo`

## What it is

`AiServices` generates an implementation of a Java interface at runtime. Annotations describe the
prompt (`@SystemMessage`, `@UserMessage`, `@V`), the return type describes what you want back
(`String`, a record, `Result<T>`, `TokenStream`), and the builder wires in models, memory, tools,
RAG and guardrails. It is the main LangChain4j programming model and the one later lessons use.

## Why it matters

An interface is easy to mock, easy to review and keeps prompts next to the method that uses them.
The cost is that a lot happens implicitly: template rendering, parameter binding, output parsing.
This lesson makes each of those visible by printing what the model actually received.

## How the code works

`ShopAssistant` uses every common binding:

| Method | Binding |
|---|---|
| `answer(@V("shop") String shop, @UserMessage String question)` | Interface-level `@SystemMessage(fromResource = "/prompts/support-system.txt")` with a `{{shop}}` variable; the `@UserMessage` parameter is the user message itself |
| `translate(@V("text"), @V("language"))` | `@UserMessage("Translate to {{language}}: {{text}}")` |
| `summarize(String text)` | One parameter: the template can call it `{{it}}` |
| `reverse(String word)` | No `@V`: `{{word}}` is resolved from the parameter **name**, which only exists with `-parameters` (set in `pom.xml`) |
| `Result<String> answerWithMetadata(...)` | Content plus token usage, finish reason, sources and tool executions |
| `TokenStream stream(...)` | Streaming; needs a `StreamingChatModel` on the builder |

`AiServicesBasics.plainAssistant` uses `AiServices.create(Assistant.class, model)`: no annotations,
the argument is the user message. `shopAssistant` uses the builder with both a chat and a streaming
model.

The demo prints the rendered system message and user message from the fake's request log, so you
can check that templates rendered as you expect:

```
system template: Spoke & Chain is open Monday to Saturday, 9:00 to 18:00.
  system sent:   You are the support assistant of Spoke & Chain, a bicycle shop. | Answer in one short sentence and never invent prices.
translate:       Bonjour
  user sent:     Translate to French: good morning
TokenStream:     11 partials -> Spoke & Chain is open Monday to Saturday, 9:00 to 18:00.
```

## Gotchas

- **Template variables without `@V` need `-parameters`.** Without the compiler flag the parameter is
  called `arg0` and `{{word}}` cannot be resolved, which fails at call time, not at startup. Either
  compile with `-parameters` or annotate every parameter with `@V`.
- **A method annotation replaces the interface annotation.** `@SystemMessage` on a method overrides
  the one on the interface; they are not concatenated.
- **`TokenStream` does nothing until `start()`.** Forgetting it gives no error and no output. Always
  register `onError`, or failures disappear.
- **`Result<T>` is the way to get metadata from a service.** Returning `String` throws away token
  usage, which you need for cost tracking.
- **Prompts from resources** (`fromResource`) are read from the classpath. A typo in the path fails
  when the service is first called.
- **Services are thread-safe, memories are per id.** One service instance can be shared; shared
  state lives in the chat memory (lesson 05), not in the proxy.

## How to run

```bash
make run-all     # or:
java -cp "target/classes:target/test-classes:$(cat target/classpath.txt)" \
  com.tutorials.langchain4j.lesson02_aiservices.AiServicesDemo
mvn test -Dgroups=unit -Dtest=AiServicesTest
```
