"""Unit tests for lesson 02 (tool use).

Author: Animesh Kumar Dubey
"""

import json

import pytest
import respx

from fakes import ANTHROPIC_BASE_URL, OPENAI_BASE_URL, recording
from tool_use import (
    WEATHER_TOOL,
    ToolLoopError,
    anthropic_tool_definitions,
    anthropic_tool_loop,
    openai_tool_definitions,
    openai_tool_loop,
    run_tool,
)

pytestmark = pytest.mark.unit


def test_tool_schema_is_strict_ready():
    schema = WEATHER_TOOL.json_schema()
    assert schema == {
        "type": "object",
        "properties": {"city": {"type": "string", "title": "City"}},
        "required": ["city"],
        "additionalProperties": False,
    }
    assert anthropic_tool_definitions([WEATHER_TOOL])[0]["input_schema"] == schema
    assert openai_tool_definitions([WEATHER_TOOL])[0]["parameters"] == schema


@pytest.mark.parametrize(
    ("name", "args", "expected"),
    [
        ("get_weather", {"city": "Paris"}, ('{"city": "Paris", "sky": "cloudy", "temp_c": 18}', False)),
        ("get_weather", {"city": "Atlantis"}, ("no weather data for 'Atlantis'", True)),
        ("get_time", {}, ("unknown tool 'get_time'", True)),
    ],
)
def test_run_tool_returns_errors_to_the_model_instead_of_raising(name, args, expected):
    assert run_tool([WEATHER_TOOL], name, args) == expected


def test_run_tool_rejects_invented_arguments():
    content, is_error = run_tool([WEATHER_TOOL], "get_weather", {"city": "Paris", "units": "F"})
    assert is_error and "extra_forbidden" in content


def test_anthropic_loop_answers_parallel_calls_in_one_user_message(router, anthropic_client):
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    route.side_effect = [
        respx.MockResponse(200, json=recording("anthropic_tool_use_turn1")),
        respx.MockResponse(200, json=recording("anthropic_tool_use_turn2")),
    ]
    run = anthropic_tool_loop(anthropic_client, "Weather in Paris and Atlantis?", [WEATHER_TOOL])
    assert run.round_trips == 2 and run.text.startswith("Paris is 18 C")
    second = json.loads(route.calls[1].request.content)["messages"]
    assert [m["role"] for m in second] == ["user", "assistant", "user"]
    results = second[2]["content"]
    assert [r["tool_use_id"] for r in results] == ["toolu_01A09q90qw90lq917835lq9", "toolu_01B19q90qw90lq917835lq9"]
    assert [r["is_error"] for r in results] == [False, True]


def test_anthropic_loop_refuses_to_run_tools_after_max_tokens(router, anthropic_client):
    cut = recording("anthropic_tool_use_turn1")
    cut["stop_reason"] = "max_tokens"
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(200, json=cut)
    with pytest.raises(ToolLoopError, match="max_tokens"):
        anthropic_tool_loop(anthropic_client, "q", [WEATHER_TOOL])


def test_anthropic_loop_gives_up_after_the_round_trip_budget(router, anthropic_client):
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(200, json=recording("anthropic_tool_use_turn1"))
    with pytest.raises(ToolLoopError, match="2 round trips"):
        anthropic_tool_loop(anthropic_client, "q", [WEATHER_TOOL], max_round_trips=2)


def test_openai_loop_echoes_calls_and_matches_outputs_by_call_id(router, openai_client):
    route = router.post(f"{OPENAI_BASE_URL}/responses")
    route.side_effect = [
        respx.MockResponse(200, json=recording("openai_tool_call_turn1")),
        respx.MockResponse(200, json=recording("openai_tool_call_turn2")),
    ]
    run = openai_tool_loop(openai_client, "Weather in Paris and Atlantis?", [WEATHER_TOOL])
    assert run.round_trips == 2 and run.text.endswith("Atlantis.")
    items = json.loads(route.calls[1].request.content)["input"]
    assert [i.get("type", "message") for i in items] == [
        "message", "function_call", "function_call", "function_call_output", "function_call_output"
    ]
    outputs = {i["call_id"]: i["output"] for i in items if i.get("type") == "function_call_output"}
    assert outputs["call_Atlantis00000000001"].startswith("ERROR: ")


def test_openai_loop_survives_malformed_argument_json(router, openai_client):
    turn1 = recording("openai_tool_call_turn1")
    turn1["output"] = turn1["output"][:1]
    turn1["output"][0]["arguments"] = '{"city": "Par'
    route = router.post(f"{OPENAI_BASE_URL}/responses")
    route.side_effect = [
        respx.MockResponse(200, json=turn1),
        respx.MockResponse(200, json=recording("openai_tool_call_turn2")),
    ]
    run = openai_tool_loop(openai_client, "q", [WEATHER_TOOL])
    sent = json.loads(route.calls[1].request.content)["input"][-1]
    assert sent["output"].startswith("ERROR: arguments are not valid JSON") and run.calls == []


def test_openai_loop_rejects_incomplete_responses(router, openai_client):
    incomplete = recording("openai_tool_call_turn1")
    incomplete["status"] = "incomplete"
    router.post(f"{OPENAI_BASE_URL}/responses").respond(200, json=incomplete)
    with pytest.raises(ToolLoopError, match="incomplete"):
        openai_tool_loop(openai_client, "q", [WEATHER_TOOL])
