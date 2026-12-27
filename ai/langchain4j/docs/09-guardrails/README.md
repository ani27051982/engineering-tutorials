# 09-guardrails

Author: Animesh Kumar Dubey

Code: `src/main/java/com/tutorials/langchain4j/lesson09_guardrails/`
Entry point: `GuardrailsDemo`

## What it is

Guardrails are checks that run around an AI service call:

- an **input guardrail** sees the user message before the model does. It can pass it
  (`success()`), rewrite it (`successWith(text)`), or stop the call (`failure(...)` or `fatal(...)`,
  both end in an `InputGuardrailException` and the model is never called).
- an **output guardrail** sees the model's answer before the caller does. It can pass it, rewrite
  it (`successWith(text)`), stop the call (`failure`, `fatal`, `failureWithMessageRemoval`), ask the
  same question again (`retry`), or ask again with an extra instruction (`reprompt(message, prompt)`).

They are attached with `@InputGuardrails` / `@OutputGuardrails` on the interface or a method, or on
the `AiServices` builder.

## Why it matters

A prompt is a request, not a guarantee. Anything that must always hold (no card numbers sent to a
provider, no prices the model made up, no competitor names, a polite tone) belongs in code that runs
on every call and can be unit tested without a model. Guardrails are also where cost hides: every
retry or reprompt is another full model call.

## How the code works

`GuardrailsBasics.SupportAssistant` has three input and three output guardrails:

| Guardrail | Kind | Result |
|---|---|---|
| `PromptInjectionGuard` | input | `fatal` on "ignore previous instructions" and similar |
| `PiiRedactor` | input | `successWith` the text with `[CARD]` and `[EMAIL]` |
| `LengthGuard` | input | `failure` above 200 characters |
| `NoInventedPriceGuard` | output | `reprompt` when a EUR amount is not in the knowledge base |
| `ToneGuard` | output | `successWith` "good question" in place of "stupid question" |
| `CompetitorGuard` | output | `failureWithMessageRemoval` when "BikeMart" is mentioned |

The demo prints every outcome:

```
blocked: InputGuardrailException: ... PromptInjectionGuard failed with this message: Blocked: ...
input rewritten: Noted: My card [CARD] and mail [EMAIL]
   model saw: My card [CARD] and mail [EMAIL]
reprompted: Please check the current price on the product page.
   model calls: 2
tone only: Good news, the Aero Helmet is yours for 49.99 EUR today.
out of retries: OutputGuardrailException: ... reached the maximum number of retries.
   model calls: 3
```

Guardrails run in the order they are listed. A rewrite is passed on, so the next guardrail sees the
rewritten text. A `fatal` result stops the chain at once; a `failure` lets the later guardrails run
and reports all failures together.

## Gotchas

All pinned in `regression/NamedRegressionTest` or `unit/GuardrailsTest`:

- **`maxRetries` counts the first attempt.** `maxRetries(3)` means at most 3 model calls in total,
  and both 0 and 1 mean a single call with no retry. The default is 2, so one retry.
- **The rejected answer stays in chat memory.** After a successful reprompt the caller gets the
  corrected answer, but memory holds the user question and the **first, rejected** answer (the
  invented price). The next turn shows the model its own bad answer. If that matters, clean memory
  yourself or use `failureWithMessageRemoval` and let the caller retry.
- **A reprompt without memory still resends the conversation.** The retry request is
  `[question, rejected answer, reprompt instruction]`, so it costs more input tokens than the first
  call.
- **A method annotation replaces the interface annotation, it does not add to it.**
  `chatToneOnly` has only `ToneGuard`, so the invented price passes straight through. Guardrails set
  on the builder override both annotations.
- **What the input guardrail rewrites is what is stored.** The redacted text goes to the model and
  into chat memory; the original card number goes nowhere. Good for privacy, surprising when you
  debug from the memory contents.
- **Guardrail classes are created by reflection** (`getDeclaredConstructor().newInstance()`), so a
  class listed in an annotation needs a no-arg constructor and must be top-level or a static nested
  class. Pass instances to the builder if a guardrail needs configuration.
- **Exceptions, not error answers.** A blocked call throws `InputGuardrailException` or
  `OutputGuardrailException`; catch them at the edge and turn them into a user-facing message.
- **Regex guards are a first line only.** The injection and PII checks here are simple patterns that
  are easy to bypass. Real systems add a classifier model, allow-lists for tools, and least privilege.

## How to run

```bash
make run-all     # or, after one build:
java -cp "target/classes:target/test-classes:$(cat target/classpath.txt)" \
  com.tutorials.langchain4j.lesson09_guardrails.GuardrailsDemo
mvn test -Dgroups=unit -Dtest=GuardrailsTest
```
