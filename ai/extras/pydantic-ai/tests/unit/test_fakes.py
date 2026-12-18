"""Unit tests for the labelled model stand-ins in fakes.py.

Author: Animesh Kumar Dubey
"""

import pytest
from pydantic import BaseModel
from pydantic_ai import Agent

from fakes import ScriptExhausted, call, chunked_stream_model, final_output, say, scripted_model

pytestmark = pytest.mark.unit


class Point(BaseModel):
    x: int
    y: int


def test_scripted_model_plays_steps_in_order():
    agent = Agent(scripted_model([say("first")]))
    assert agent.run_sync("hi").output == "first"


def test_scripted_model_counts_steps_per_run_not_per_model_instance():
    model = scripted_model([say("only step")])
    agent = Agent(model)
    assert agent.run_sync("one").output == "only step"
    assert agent.run_sync("two").output == "only step"


def test_running_past_the_script_fails_loudly():
    agent = Agent(scripted_model([call("echo", text="x")]))

    @agent.tool_plain
    def echo(text: str) -> str:
        return text

    with pytest.raises(ScriptExhausted, match="script has 1 steps"):
        agent.run_sync("go")


def test_final_output_targets_whatever_output_tool_name_the_agent_uses():
    agent = Agent(scripted_model([final_output({"x": 1, "y": 2})]), output_type=Point)
    assert agent.run_sync("p").output == Point(x=1, y=2)


def test_chunked_stream_model_streams_valid_partials():
    agent = Agent(chunked_stream_model({"x": 10, "y": 20}, chunk=4), output_type=Point)
    with agent.run_stream_sync("p") as result:
        partials = list(result.stream_output(debounce_by=None))
    assert partials[-1] == Point(x=10, y=20)
    assert len(partials) >= 2
