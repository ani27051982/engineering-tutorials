"""Lesson 02: the tool-use round trip, written by hand in both SDKs.

Author: Animesh Kumar Dubey

The loop is the same idea in both APIs: send tools, the model answers with one or
more tool calls, you run them, you send every result back, repeat until the model
answers in text. The wire shapes differ, and the differences are where bugs live:

* Anthropic: ``stop_reason == "tool_use"``; calls are ``tool_use`` content blocks;
  results are ``tool_result`` blocks inside ONE following ``user`` message, matched
  by ``tool_use_id``; failures go back as ``is_error: true``.
* OpenAI Responses: calls are ``function_call`` output items with a ``call_id`` and
  ``arguments`` as a JSON *string*; results are ``function_call_output`` input items
  matched by ``call_id``. With ``store=False`` you must echo the model's own output
  items back in ``input`` so the model sees its calls.

Arguments are validated with pydantic before a tool runs: the model is untrusted
input, even with ``strict`` schemas.
"""

from __future__ import annotations

import json
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any

import anthropic
import openai
from pydantic import BaseModel, ConfigDict, ValidationError

from provider_models import ANTHROPIC_MODEL, OPENAI_MODEL


class ToolFailed(Exception):
    """Raised by a tool for an expected failure the model should see and handle."""


class ToolLoopError(RuntimeError):
    """The loop stopped for a reason that is not a finished answer."""


@dataclass(frozen=True)
class ToolSpec:
    """One tool: a name, a description for the model, an argument model, a function."""

    name: str
    description: str
    args: type[BaseModel]
    fn: Callable[[Any], Any]

    def json_schema(self) -> dict[str, Any]:
        schema = self.args.model_json_schema()
        schema.pop("title", None)  # noise for the model, and it changes if the class is renamed
        return schema


# ---------------------------------------------------------------- the one demo tool

WEATHER = {"Paris": {"temp_c": 18, "sky": "cloudy"}, "Tokyo": {"temp_c": 22, "sky": "clear"}}


class WeatherArgs(BaseModel):
    # extra="forbid" emits additionalProperties: false, which both providers'
    # strict mode require, and rejects invented arguments at validation time.
    model_config = ConfigDict(extra="forbid")
    city: str


def get_weather(args: WeatherArgs) -> dict[str, Any]:
    if args.city not in WEATHER:
        raise ToolFailed(f"no weather data for {args.city!r}")
    return {"city": args.city, **WEATHER[args.city]}


WEATHER_TOOL = ToolSpec("get_weather", "Current weather for a city.", WeatherArgs, get_weather)


def run_tool(tools: list[ToolSpec], name: str, raw_args: dict[str, Any]) -> tuple[str, bool]:
    """Run one call and return ``(content, is_error)``. Never raises for model
    mistakes (unknown tool, bad arguments, ToolFailed): those go back to the model as
    an error result so it can recover. Real bugs (any other exception) propagate."""
    spec = next((t for t in tools if t.name == name), None)
    if spec is None:
        return f"unknown tool {name!r}", True
    try:
        args = spec.args.model_validate(raw_args)
        return json.dumps(spec.fn(args), sort_keys=True), False
    except ValidationError as error:
        return f"invalid arguments: {error.errors(include_url=False)}", True
    except ToolFailed as error:
        return str(error), True


@dataclass
class ToolRun:
    """The outcome of one loop: final text, the model round trips, every call made."""

    text: str = ""
    round_trips: int = 0
    calls: list[dict[str, Any]] = field(default_factory=list)


# ---------------------------------------------------------------- Anthropic


def anthropic_tool_definitions(tools: list[ToolSpec]) -> list[dict[str, Any]]:
    return [
        {"name": t.name, "description": t.description, "input_schema": t.json_schema(), "strict": True}
        for t in tools
    ]


def anthropic_tool_loop(
    client: anthropic.Anthropic, question: str, tools: list[ToolSpec], *, max_round_trips: int = 4
) -> ToolRun:
    run = ToolRun()
    messages: list[Any] = [{"role": "user", "content": question}]
    for _ in range(max_round_trips):
        message = client.messages.create(
            model=ANTHROPIC_MODEL,
            max_tokens=1024,
            tools=anthropic_tool_definitions(tools),
            # "auto": newer models reject forced tool_choice ("any"/"tool") with a 400.
            tool_choice={"type": "auto"},
            messages=messages,
        )
        run.round_trips += 1
        if message.stop_reason in ("end_turn", "stop_sequence"):
            run.text = "".join(b.text for b in message.content if b.type == "text")
            return run
        if message.stop_reason != "tool_use":
            # max_tokens can cut a tool_use block in half; refusal has no answer to use.
            raise ToolLoopError(f"stopped with {message.stop_reason!r}")
        # Append the assistant turn exactly as returned (text + tool_use blocks).
        messages.append(message.to_param())
        results = []
        for block in message.content:
            if block.type != "tool_use":
                continue
            content, is_error = run_tool(tools, block.name, block.input)
            run.calls.append({"name": block.name, "input": block.input, "is_error": is_error})
            results.append({"type": "tool_result", "tool_use_id": block.id, "content": content, "is_error": is_error})
        # All results in ONE user message: splitting parallel results across messages
        # teaches the model to stop calling tools in parallel.
        messages.append({"role": "user", "content": results})
    raise ToolLoopError(f"no final answer after {max_round_trips} round trips")


# ---------------------------------------------------------------- OpenAI


def openai_tool_definitions(tools: list[ToolSpec]) -> list[dict[str, Any]]:
    return [
        {"type": "function", "name": t.name, "description": t.description, "parameters": t.json_schema(), "strict": True}
        for t in tools
    ]


def openai_tool_loop(client: openai.OpenAI, question: str, tools: list[ToolSpec], *, max_round_trips: int = 4) -> ToolRun:
    run = ToolRun()
    items: list[Any] = [{"role": "user", "content": question}]
    for _ in range(max_round_trips):
        response = client.responses.create(
            model=OPENAI_MODEL,
            input=items,
            tools=openai_tool_definitions(tools),
            store=False,
            # Nothing is stored, so the reasoning items echoed below must carry their own content.
            include=["reasoning.encrypted_content"],
        )
        run.round_trips += 1
        if response.status != "completed":
            raise ToolLoopError(f"response status {response.status!r}")
        calls = [item for item in response.output if item.type == "function_call"]
        if not calls:
            run.text = response.output_text
            return run
        # Echo every output item (calls, and reasoning items on reasoning models)
        # so the next request contains the model's own turn.
        items.extend(item.model_dump(exclude_none=True) for item in response.output)
        for call in calls:
            try:
                raw = json.loads(call.arguments)  # arguments is a JSON string, not a dict
            except json.JSONDecodeError:
                content, is_error = f"arguments are not valid JSON: {call.arguments!r}", True
            else:
                content, is_error = run_tool(tools, call.name, raw)
                run.calls.append({"name": call.name, "input": raw, "is_error": is_error})
            # function_call_output has no is_error flag: say it in the text.
            output = f"ERROR: {content}" if is_error else content
            items.append({"type": "function_call_output", "call_id": call.call_id, "output": output})
    raise ToolLoopError(f"no final answer after {max_round_trips} round trips")


# ---------------------------------------------------------------- demo


def main() -> None:
    import respx

    from fakes import ANTHROPIC_BASE_URL, OPENAI_BASE_URL, offline_anthropic, offline_openai, recording

    router = respx.Router(assert_all_called=False)
    route_a = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    route_a.side_effect = [
        respx.MockResponse(200, json=recording("anthropic_tool_use_turn1")),
        respx.MockResponse(200, json=recording("anthropic_tool_use_turn2")),
    ]
    route_o = router.post(f"{OPENAI_BASE_URL}/responses")
    route_o.side_effect = [
        respx.MockResponse(200, json=recording("openai_tool_call_turn1")),
        respx.MockResponse(200, json=recording("openai_tool_call_turn2")),
    ]
    question = "Weather in Paris and Atlantis?"
    for name, run in (
        ("anthropic", anthropic_tool_loop(offline_anthropic(router), question, [WEATHER_TOOL])),
        ("openai   ", openai_tool_loop(offline_openai(router), question, [WEATHER_TOOL])),
    ):
        print(f"{name}: {run.round_trips} round trips, calls={run.calls}")
        print(f"{name}: {run.text}")
    last = json.loads(route_a.calls.last.request.content)
    print("anthropic tool_result message:", json.dumps(last["messages"][-1], sort_keys=True))


if __name__ == "__main__":
    main()
