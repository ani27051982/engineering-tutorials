"""Deterministic model stand-ins built on pydantic-ai's own FunctionModel.

Author: Animesh Kumar Dubey

Pydantic AI ships two offline models: ``TestModel`` (calls every tool with
schema-valid generated arguments, then returns generated output) and
``FunctionModel`` (you write the function that plays the model). The helpers here
are thin, clearly labelled stand-ins on top of ``FunctionModel``:

* ``scripted_model``: answer number N of a run is ``steps[N]`` (a ``ModelResponse``
  or a function of the history). Good for "first call this tool, then that one".
* ``chunked_stream_model``: streams a fixed JSON object for an output tool in small
  chunks, to exercise streaming structured output.
"""

from __future__ import annotations

import offline  # noqa: F401  (must run before pydantic_ai is imported)

import json
from collections.abc import AsyncIterator, Callable, Sequence
from typing import Any

from pydantic_ai.messages import ModelMessage, ModelResponse, TextPart, ToolCallPart
from pydantic_ai.models.function import AgentInfo, DeltaToolCall, DeltaToolCalls, FunctionModel

Step = ModelResponse | Callable[[list[ModelMessage], AgentInfo], ModelResponse]


class ScriptExhausted(AssertionError):
    """The agent asked the scripted model for more answers than the script has."""


def responses_so_far(messages: list[ModelMessage]) -> int:
    return sum(isinstance(m, ModelResponse) for m in messages)


def scripted_model(steps: Sequence[Step], *, name: str = "scripted") -> FunctionModel:
    """A model that plays ``steps`` in order, one per model request in the run."""

    def play(messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        index = responses_so_far(messages)
        if index >= len(steps):
            raise ScriptExhausted(f"script has {len(steps)} steps, agent asked for step {index + 1}")
        step = steps[index]
        return step(messages, info) if callable(step) else step

    return FunctionModel(play, model_name=name)


def call(tool: str, **args: Any) -> ModelResponse:
    """One tool call (shorthand for scripts)."""
    return ModelResponse(parts=[ToolCallPart(tool, args)])


def say(text: str) -> ModelResponse:
    """A plain text answer (shorthand for scripts)."""
    return ModelResponse(parts=[TextPart(text)])


def final_output(args: dict[str, Any], *, tool_index: int = 0) -> Callable[[list[ModelMessage], AgentInfo], ModelResponse]:
    """Call the agent's output tool (whatever name pydantic-ai gave it) with ``args``."""

    def step(messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        return ModelResponse(parts=[ToolCallPart(info.output_tools[tool_index].name, args)])

    return step


def chunked_stream_model(payload: dict[str, Any], *, chunk: int = 8, output_tool: str | None = None) -> FunctionModel:
    """Stream ``payload`` as the arguments of an output tool, ``chunk`` characters at a time."""
    text = json.dumps(payload)

    async def stream(messages: list[ModelMessage], info: AgentInfo) -> AsyncIterator[DeltaToolCalls]:
        name = output_tool or info.output_tools[0].name
        for i in range(0, len(text), chunk):
            yield {0: DeltaToolCall(name=name if i == 0 else None, json_args=text[i : i + chunk])}

    return FunctionModel(stream_function=stream, model_name="chunked-stream")
