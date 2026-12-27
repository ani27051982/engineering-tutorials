# 03. Structured output

Author: Animesh Kumar Dubey

## What it is

Getting typed, validated data out of a model, and what to do when the model gets it wrong.
The schema is `TicketTriage` (category, priority 1 to 5, a summary of at most twelve words, an
optional order id).

- `lc_structured/schemas.py`: the Pydantic schema. Its docstring and field descriptions become
  the schema the model reads; its constraints run on the model's output.
- `lc_structured/structured.py`: `with_structured_output` (tool calling), `include_raw=True`,
  `PydanticOutputParser` with format instructions in the prompt, streaming partial JSON with
  `JsonOutputParser`, and a bounded validate-and-repair loop.
- `lc_structured/fakes.py`: scripted good and bad tool calls, and responders that fix their
  output after one complaint or never do.

## Why it matters

Structured output is where model output becomes data that other systems trust. A priority of 9,
a category that is not in the enum, or a paragraph where you asked for a short summary should
fail loudly at the boundary, and the system needs a policy for that failure: surface it, repair
it, or ask again, with a limit on how many paid calls a repair may take.

## How the code works

`triage_with_tools` uses `model.with_structured_output(TicketTriage)`. Under the hood LangChain
calls `bind_tools([TicketTriage], tool_choice="any")` and parses the tool call with
`PydanticToolsParser`. The demo runs this real code path on `ToolCallingFakeChatModel`, because
`GenericFakeChatModel` has no `bind_tools`.

`triage_with_raw` adds `include_raw=True`, which never raises: it returns `raw`, `parsed` and
`parsing_error`, so you can log the raw message and count failures.

`triage_with_parser` works with any text model: format instructions in the system prompt, the
reply through `PydanticOutputParser`, which strips Markdown code fences first.

`triage_with_repair` parses, and on failure sends back the model's own bad output as an
`AIMessage` plus the short validation error, asking for corrected JSON. It stops after
`max_attempts` and returns every error it saw.

## Gotchas

- `with_structured_output` needs a model that implements `bind_tools`. The base class raises
  `NotImplementedError`, which is what you get from `GenericFakeChatModel`.
- Without `include_raw=True`, invalid arguments raise `ValidationError` from inside the chain.
  With it, nothing raises, so you must check `parsing_error` yourself.
- A model can answer in prose and call no tool, above all one that does not accept a forced
  `tool_choice`. `with_structured_output` then returns `None` without an error, and
  `include_raw=True` gives `parsed=None` with `parsing_error=None`. `triage_with_tools` turns
  this into an exception.
- Field descriptions are prompt text. A vague description is a vague instruction.
- `JsonOutputParser` streams partial objects that are not validated. Validate the last one.
- A repair loop is a cost multiplier. Bound it, and send the error back with the bad output so
  the model fixes it instead of starting over.
- Providers with native JSON schema support can enforce the shape with
  `method="json_schema"`; constraints such as `le=5` or custom validators still only run in
  Pydantic on your side.

## How to run

```bash
make run L=03
python -m pytest tests/unit/test_03_structured_output.py
```
