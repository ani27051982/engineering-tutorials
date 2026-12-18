# 05-chat-memory

Author: Animesh Kumar Dubey

Code: `src/main/java/com/tutorials/langchain4j/lesson05_chatmemory/`
Entry point: `ChatMemoryDemo`

## What it is

Models are stateless: each request must carry the conversation. A `ChatMemory` decides which past
messages go into the next request, and a `ChatMemoryStore` decides where they live. An AI service
uses one memory (`chatMemory(...)`) or one memory per id (`chatMemoryProvider(...)` plus a
`@MemoryId` parameter).

## Why it matters

Memory is a cost and a correctness decision at the same time. Keep too little and the assistant
forgets the user's name; keep too much and every turn pays for the whole history, until the context
window overflows. In a multi-user service, a missing `@MemoryId` means users read each other's
conversations.

## How the code works

| Piece | Class | Notes |
|---|---|---|
| Window by messages | `MessageWindowChatMemory.withMaxMessages(n)` | keeps the last `n` messages; the system message is never evicted |
| Window by tokens | `TokenWindowChatMemory.withMaxTokens(n, estimator)` | needs a `TokenCountEstimator`; here the `WordTokenCountEstimator` stand-in |
| One memory per user | `chatMemoryProvider(id -> ...)` and `@MemoryId String userId` | memories are created lazily per id |
| Persistence | `MapChatMemoryStore`, `JdbcChatMemoryStore` | both store the list as JSON via `ChatMessageSerializer` |

`JdbcChatMemoryStore` is a small custom store over plain JDBC: one row per memory id, the messages
as `JSONB`, an upsert with `ON CONFLICT`. Its table name is validated because identifiers cannot be
bound as parameters. The integration test runs it against Postgres and shows that a new service
instance over the same table remembers the user.

The fake model only knows what is in the request, so "forgetting" is real: once the message with
the name is evicted, the answer changes.

```
window(10):       Your name is Ana. [5 messages kept]
window(3):        I do not know your name yet. [3 messages kept]
tokenWindow(40):  I do not know your name yet. [4 messages kept]
@MemoryId ana:    Your name is Ana.
@MemoryId ben:    Your name is Ben.
after restart:    Your name is Ana.
```

## Gotchas

- **The system message counts toward the window and is never evicted.** `withMaxMessages(3)` with a
  system message leaves room for two conversation messages, not three.
- **Evicting a tool call evicts its results too.** A `ToolExecutionResultMessage` without the
  `AiMessage` that requested it is rejected by most providers, so the window drops the orphans. The
  window can therefore shrink by more than one message at a time (`unit/ChatMemoryTest`).
- **The memory object is a view when a store is set.** Messages live in the store; `messages()` reads
  and windows them, and every change writes the whole list back. For a database store that is one
  read and one write per message added: batch or cache if that matters.
- **With RAG, memory stores the augmented user message,** retrieved passages included, so every later
  turn re-sends old context and the window fills much faster than the chat suggests (pinned in
  `regression/NamedRegressionTest`). Size windows for it, or use a smaller `maxResults`.
- **The store holds everything the service adds**, including the rejected answer of an output
  guardrail (lesson 09) and the redacted, not the original, text of an input guardrail. Think about
  what personal data ends up in that table, and add retention (`deleteMessages`, an `updated_at`
  column, a cleanup job).
- **Token windows are only as good as the estimator.** The stand-in counts words; real tokenizers
  count sub-words and differ per model. Use the provider's estimator in production.
- **`@MemoryId` must be unique per conversation, not per user,** if one user can have several chats.

## How to run

```bash
make run-all     # or:
java -cp "target/classes:target/test-classes:$(cat target/classpath.txt)" \
  com.tutorials.langchain4j.lesson05_chatmemory.ChatMemoryDemo
mvn test -Dgroups=unit -Dtest=ChatMemoryTest
PGVECTOR_URL=postgresql://postgres@127.0.0.1:5433/ai mvn test -Dgroups=integration -Dtest=JdbcChatMemoryIntegrationTest
```
