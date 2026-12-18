# 01-chat-and-streaming

Author: Animesh Kumar Dubey

Code: `src/main/java/com/tutorials/langchain4j/lesson01_chatstreaming/`
Entry point: `ChatAndStreamingDemo`

## What it is

The low-level API every other lesson sits on: `ChatModel` for request and response, and
`StreamingChatModel` for token-by-token output. LangChain4j 1.x replaced the 0.x `generate(...)`
methods with `chat(ChatRequest)` and a `ChatResponse` that carries the `AiMessage`, `TokenUsage`,
`FinishReason` and response metadata.

## Why it matters

AI services, memory, RAG and agents are layers over these two interfaces. When something goes wrong
in production (a cut-off answer, a cost spike, a stream that never ends) you debug it here: which
parameters actually reached the model, why it stopped, how many tokens it used.

## How the code works

`ChatBasics` shows three calling styles, from least to most control:

| Style | Call | You get |
|---|---|---|
| One-liner | `model.chat("question")` | the text only |
| Messages | `model.chat(SystemMessage, UserMessage)` | `ChatResponse` with usage and finish reason |
| Full request | `model.chat(ChatRequest)` | per-request parameters: temperature, `maxOutputTokens`, stop sequences, tools, response format |

The model is built with **default request parameters** (`modelName=fake-small`,
`temperature=0.7`), as a provider builder would set them. `askWithParameters` sends `temperature=0.0`
and `maxOutputTokens=6` in the request. The default `ChatModel.chat(ChatRequest)` merges the two
with `defaultRequestParameters().overrideWith(request.parameters())`: request values win field by
field, everything else keeps the default. The demo prints the merged request: `model=fake-small
temperature=0.0`. The answer is cut at six words and the finish reason is `LENGTH`.

`RecordingListener` is a `ChatModelListener`. It sees the merged request and every response or
error, which makes it the right place for logging, metrics and tracing.

`StreamingBasics.CollectingHandler` implements `StreamingChatResponseHandler`. It overrides the
context-aware `onPartialResponse(PartialResponse, PartialResponseContext)` and cancels through
`context.streamingHandle().cancel()` after N partials.

```
streamed partials:   23 -> LangChain4j is a Java library for LLM apps. ...
cancelled after 3:   'LangChain4j is a' complete=false
listener:            request model=fake-small temperature=0.0 messages=1
listener:            response finish=LENGTH tokens=9
```

## Gotchas

- **After `cancel()`, do not count on `onCompleteResponse` or `onError` arriving** (the stand-in
  sends neither). If you wait on a future that only those callbacks complete, you may wait forever. The handler completes its own future when it
  cancels, and `await()` has a timeout anyway: never block on a network stream without one.
- **Parameters merge per field, not per object.** Setting `temperature` in the request does not
  reset `modelName` or anything else the model was built with. Read the listener output, not your
  code, to know what was sent.
- **`LENGTH` is not an error.** A truncated answer arrives as a normal `ChatResponse`. Check
  `finishReason()` before you parse it as JSON or show it as complete.
- **`chat(String)` hides the metadata.** It is fine for a demo; in services you usually want the
  `ChatResponse` for token accounting.
- **Callbacks run on the provider's thread.** Real providers call the handler from an HTTP client
  thread. Do not block in it and do not touch thread-confined state (UI, request scope) from it.
- **Implementing a model:** override `doChat`, not `chat`. The default `chat` does the parameter
  merge and listener calls; overriding it silently skips both.

## How to run

```bash
make run-all     # or, after one build:
java -cp "target/classes:target/test-classes:$(cat target/classpath.txt)" \
  com.tutorials.langchain4j.lesson01_chatstreaming.ChatAndStreamingDemo
mvn test -Dgroups=unit -Dtest=ChatAndStreamingTest
```
