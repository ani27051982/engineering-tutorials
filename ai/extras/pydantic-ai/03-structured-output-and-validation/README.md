# 03: Output validators, unions and streaming structured output

Author: Animesh Kumar Dubey

## What

A refund decision agent whose output is `RefundDecision | Escalation`, an output
validator that applies business rules using the run's deps, a comparison of the three
output modes, and a streamed `Draft` reply validated as it arrives.

## Why

A JSON schema can say "amount is a positive decimal". It cannot say "amount is not
larger than this invoice", because that needs data. Output validators close that gap
and keep the rule next to the agent, where every caller benefits. Union outputs let
the model pick an outcome instead of overloading one type with flags. Streaming lets
a user watch a long answer form, but only if partial data is handled correctly.

## How the code works

* `output_type=[ToolOutput(RefundDecision, name="approve_refund"), ToolOutput(Escalation, name="escalate")]`
  gives the model two output tools with names and descriptions you chose.
* `enforce_refund_policy` (an `@agent.output_validator`) either returns the output,
  returns a **different** output (a large refund becomes an `Escalation`, no retry),
  or raises `ModelRetry` (refund larger than the invoice).
* `retries=AgentRetries(tools=1, output=2)` keeps separate budgets for tools and for
  output validation.
* `output_modes()` runs a spy model under `Draft`, `NativeOutput(Draft)` and
  `PromptedOutput(Draft)` and records what each mode gives the model.
* `stream_draft()` uses `run_stream_sync` and `stream_output(debounce_by=None)` over
  `fakes.chunked_stream_model`, which streams the output tool's JSON 16 characters
  at a time.

## Output modes

| Mode | The model gets | Use when |
|---|---|---|
| `tool` (default) | an output tool per type, text not allowed | most portable; works with any tool calling model |
| `NativeOutput` | provider JSON schema mode, no output tools | the provider supports structured outputs and you want no extra tool |
| `PromptedOutput` | the schema inside the instructions, text back | the model has neither tools nor JSON mode |

## Gotchas

* **Validators run on every partial while streaming** (`ctx.partial_output=True`).
  Return early for partials. A validator that raises `ModelRetry` on an incomplete
  draft silently drops every partial (named regression in `test_named_bugs.py`).
* **`stream_output()` debounces by 0.1 s by default**, grouping chunks by wall clock
  time. Right for a UI, wrong for a test: pass `debounce_by=None`.
* **Schema errors come before the validator**: a negative amount never reaches
  `enforce_refund_policy`; it is a `validation_error` retry.
* **Rewriting the output in a validator is silent** to the model. Log it if you need
  an audit trail.
* Unnamed union members get tools named `final_result_<Type>`; renaming a class
  renames the tool the model sees and breaks cached prompts. Name them explicitly.

## How to run

```bash
make test-unit PYTHON=/path/to/venv/bin/python     # tests/unit/test_structured_output.py
PYDANTIC_AI_NO_VERSION_CHECK=1 PYTHONPATH=.:03-structured-output-and-validation python -m structured_output
```
