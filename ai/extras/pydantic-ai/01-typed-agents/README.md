# 01: Typed agents, output types, TestModel and FunctionModel

Author: Animesh Kumar Dubey

## What

A ticket triage agent whose result is a `Triage` object (category, priority 1 to 4,
summary). Two offline models drive it: `TestModel` and a keyword rule stand-in
built on `FunctionModel`.

## Why

The output type is the contract between the agent and the rest of your system.
With `output_type=Triage`, callers either get a valid `Triage` or an exception;
they never handle a string that "usually" parses. Testing the agent then splits
into two questions with two tools:

* Does the plumbing work (schema, validation, wiring)? `TestModel` answers that. It
  ignores the prompt and generates schema-valid data.
* Does the agent behave (which category for which ticket)? `FunctionModel` answers
  that. You write the function that plays the model.

## How the code works

* `build_triage_agent(model)` is a factory, so each caller (and test) picks a model.
  Passing `None` builds an agent that fails at run time, not at import time.
* `keyword_triage_model()` reads the latest user prompt and replies like a real model
  in tool output mode: one call to the output tool named in `info.output_tools`.
* `output_contract()` uses a spy `FunctionModel` to record what the model is shown:
  the output tool `final_result`, its JSON schema (enum, minimum, maximum), output
  mode `tool`, and `allow_text_output=False`.

## Gotchas

* With a structured `output_type`, a plain text reply is not accepted. The model is
  asked again, and after the retry budget the run raises `UnexpectedModelBehavior`.
* `TestModel(custom_output_args=...)` is still validated: invalid args fail the run.
  Use it to test your error handling, not to bypass the schema.
* `TestModel` output is meaningless data. Never assert on its values, only on types.
* Do not read the output tool name from a constant. It is `final_result` for one
  type, `final_result_<Type>` for an unnamed union, or the `ToolOutput(name=...)` you
  chose. Use `info.output_tools[i].name`, as `fakes.final_output` does.
* `Field(ge=1, le=4)` becomes `minimum`/`maximum` in the schema the model sees, so
  constraints double as instructions.

## How to run

```bash
make test-unit PYTHON=/path/to/venv/bin/python     # tests/unit/test_typed_agents.py
PYDANTIC_AI_NO_VERSION_CHECK=1 PYTHONPATH=.:01-typed-agents python -m typed_agents
```
