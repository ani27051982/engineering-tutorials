"""Golden message traces for every lesson's demo.

Author: Animesh Kumar Dubey

Each demo is deterministic (fake models, no clock, no randomness), so its full
message trace is pinned in tests/regression/golden/<lesson>.json. A diff here
means a library upgrade or a code change altered what the agent says or does:
review it, then `make golden` if it is intended.
"""

from __future__ import annotations

import pytest

pytestmark = pytest.mark.regression


def test_01_agent_loop(golden):
    from agent_loop.demo import run_demo

    golden("01-agent-loop", {
        name: {"answer": r.answer, "stop_reason": r.stop_reason.value, "steps": r.steps,
               "tool_calls_made": r.tool_calls_made, "trace": r.trace()}
        for name, r in run_demo().items()
    })


def test_02_react_agent(golden):
    from react_agent.demo import golden as data

    golden("02-react-agent", data())


def test_03_graphs_and_state(golden):
    from graphs_state.demo import golden as data

    golden("03-graphs-and-state", data())


def test_04_memory_and_checkpoints(golden):
    from memory_checkpoints.demo import run_demo

    golden("04-memory-and-checkpoints", run_demo())


def test_05_human_approval(golden):
    from human_approval.demo import golden as data

    golden("05-human-approval", data())


def test_06_multi_agent(golden):
    from multi_agent.demo import golden as data

    golden("06-multi-agent", data())


def test_07_plan_execute_reflect(golden):
    from plan_execute.demo import golden as data

    golden("07-plan-execute-reflect", data())


def test_08_agent_safety(golden):
    from agent_safety.demo import golden as data

    golden("08-agent-safety", data())
