"""Unit tests for lesson 07: planner, executor and the critique-and-retry loop.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain_core.exceptions import OutputParserException
from pydantic import ValidationError

from agentkit.fakes import RuleChatModel, call_tools, tool_call
from plan_execute.workflow import Plan, build_workflow, calculator, search_docs, stubborn_writer_policy, task

pytestmark = pytest.mark.unit
GOAL = "How much does shipping 3 books to Canada cost?"


def test_planner_output_is_validated_by_the_plan_schema():
    assert Plan(steps=[{"tool": "calculator", "input": "1+1"}]).steps[0].tool == "calculator"
    with pytest.raises(ValidationError):
        Plan(steps=[])


def test_plan_with_unknown_tool_is_rejected_before_anything_runs():
    bad = RuleChatModel(policy=lambda m: call_tools(tool_call("Plan", {"steps": [{"tool": "shell", "input": "rm -rf /"}]}, "p")))
    with pytest.raises((ValidationError, OutputParserException)):
        build_workflow(planner=bad).invoke(task(GOAL))


def test_executor_runs_every_step_in_order():
    out = build_workflow().invoke(task(GOAL))
    assert [r.split(":")[0] for r in out["results"]] == ["RESULT search_docs", "RESULT calculator"]
    assert out["results"][1].endswith("18.50")


def test_reflection_fixes_the_draft_on_the_second_attempt():
    out = build_workflow().invoke(task(GOAL))
    assert (out["status"], out["attempts"]) == ("accepted", 2)
    assert out["critiques"] == ["cite the source document"]
    assert "[source: rates.md]" in out["draft"]


def test_budget_stops_a_critic_that_is_never_satisfied():
    out = build_workflow(writer=RuleChatModel(policy=stubborn_writer_policy)).invoke(task(GOAL, max_attempts=3))
    assert (out["status"], out["attempts"], len(out["critiques"])) == ("budget_exhausted", 3, 3)


def test_failed_step_is_recorded_not_raised():
    planner = RuleChatModel(policy=lambda m: call_tools(tool_call("Plan", {"steps": [{"tool": "calculator", "input": "2 ** 10"}]}, "p")))
    out = build_workflow(planner=planner).invoke(task(GOAL, max_attempts=1))
    assert out["results"][0].startswith("RESULT calculator: ERROR ValueError")
    assert out["status"] == "budget_exhausted"


@pytest.mark.parametrize("expr, value", [("1 + 2 * 3", "7.00"), ("10 / 4", "2.50"), ("5 - 7", "-2.00")])
def test_calculator_handles_arithmetic(expr, value):
    assert calculator(expr) == value


@pytest.mark.parametrize("expr", ["__import__('os').system('id')", "2 ** 100000", "[1, 2]"])
def test_calculator_refuses_anything_else(expr):
    with pytest.raises(ValueError):
        calculator(expr)


def test_search_docs_cites_its_source():
    assert search_docs("Canada rates").endswith("[source: rates.md]")
    assert search_docs("mars") == "no results"
