# 04-tools

Author: Animesh Kumar Dubey

Code: `src/main/java/com/tutorials/langchain4j/lesson04_tools/`
Entry point: `ToolsDemo`

## What it is

Tools (function calling) let the model ask your code to do something: look up an order, convert a
currency, book a repair. A method annotated with `@Tool` becomes a `ToolSpecification` (name,
description, JSON schema of the parameters from `@P`). The model answers with
`ToolExecutionRequest`s instead of text; the AI service runs them, sends back
`ToolExecutionResultMessage`s and calls the model again, until the model answers in text.

## Why it matters

Tools are where an LLM touches real systems, so this is where production incidents happen: loops
that never end, exception messages with table names sent to a third-party model, a hallucinated tool
name that crashes the request, malformed JSON arguments. LangChain4j 1.x has a hook for each of
these. This lesson uses all of them.

## How the code works

`ShopTools` has three tools. `orderStatus` throws for unknown ids (with a message that leaks a table
name on purpose), `convert` is pure, and `bookRepair` uses `ReturnBehavior.IMMEDIATE`.

`ToolsBasics.agent` is the default service. `hardenedAgent` is the production variant:

| Builder setting | What it handles |
|---|---|
| `maxToolCallingRoundTrips(n)` | bounds the model and tool loop (replaces the deprecated `maxSequentialToolsInvocations`) |
| `toolExecutionErrorHandler` | a tool threw: log the real reason, decide what text the model sees |
| `toolArgumentsErrorHandler` | the arguments JSON could not be parsed or bound |
| `hallucinatedToolNameStrategy` | the model called a tool that does not exist |

The fake model shows both calling patterns: several order ids give **parallel** calls (several
`ToolExecutionRequest`s in one `AiMessage`), "convert the total of order A-1001" gives **sequential**
calls (the second call needs the first result).

`ManualToolLoop` does the same loop by hand with `ToolSpecifications.toolSpecificationsFrom` and
`DefaultToolExecutor`, which is what you write when you need full control (approval steps, custom
logging, persisting each step). It does not run the tool calls of its last allowed round: no model call
is left to read the results, and a tool may have side effects.

```
parallel:       Your order A-1001: SHIPPED, total 114.90 USD. Your order A-1002: PACKING, total 42.00 USD.
sequential:     That is 105.71. (2 tool calls)
tool error:     Sorry, I could not do that (No order with id Z-9999 in table shop.orders)
sanitised:      Sorry, I could not do that (Tool orderStatus failed: the order was not found.)
round-trip cap: Something is wrong, exceeded 2 tool calling round trips (maxToolCallingRoundTrips)
IMMEDIATE:      content=null tool result=REPAIR-321
```

## Gotchas

Pinned in `regression/NamedRegressionTest`:

- **The default error handling sends the exception message to the model.** `No order with id Z-9999
  in table shop.orders` goes to the provider and often back to the user. Set a
  `toolExecutionErrorHandler` that returns a safe message.
- **By default a hallucinated tool name or broken arguments abort the whole call** with a
  `RuntimeException`. Usually you want the model to see an error and try again: set
  `hallucinatedToolNameStrategy` and `toolArgumentsErrorHandler`.
- **`maxToolCallingRoundTrips(n)` allows `n - 1` tool rounds.** The counter is checked on every
  model response, including the final text answer, so `1` rejects even a single tool call and `2`
  allows one round. Size it as "tool rounds plus one". The default is 100, far too many for a
  user-facing request.
- **`IMMEDIATE` tools leave `Result.content()` null.** The tool result is in
  `result.toolExecutions()`. It is only allowed on methods returning `Result<T>`, and it skips the
  second model call (cheaper, exact, but no natural-language answer).
- **Tool order is reflection order.** `toolSpecificationsFrom(Class)` returns methods in whatever
  order the JVM gives; sort by name before comparing or logging (the golden file does).

Not pinned, still worth knowing:

- Descriptions are prompts. The model picks tools from `@Tool` and `@P` text alone; vague text gives
  wrong calls. Review them like code.
- Tools run one after another on the caller's thread by default. For parallel calls,
  `executeToolsConcurrently()` (or `executeToolsConcurrently(executor)`) on the builder runs them at
  the same time.
- Never trust tool arguments: they are model output. Validate ids and amounts as you would user
  input.

## How to run

```bash
make run-all     # or:
java -cp "target/classes:target/test-classes:$(cat target/classpath.txt)" \
  com.tutorials.langchain4j.lesson04_tools.ToolsDemo
mvn test -Dgroups=unit -Dtest=ToolsTest
```
