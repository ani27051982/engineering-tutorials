"""Plan -> execute -> write -> critique -> (retry | stop), as one StateGraph.

Author: Animesh Kumar Dubey

    START -> planner -> executor --(steps left)--> executor
                           +--(plan done)--> writer -> critic --(passed)--> END
                                               ^          +--(failed, budget left)--> writer
                                               |          +--(failed, budget spent)--> END
                                               +----------+

Why split a ReAct loop like this:
- The planner commits to the whole route up front (one expensive call), the
  executor runs cheap deterministic steps without asking a model each time,
  and the plan is inspectable / approvable before anything runs.
- Reflection catches what a single pass misses, but every retry costs a model
  call and can loop forever on a critic that is never satisfied. `max_attempts`
  is the hard budget; the run ends with status "budget_exhausted", never hangs.
"""

from __future__ import annotations

import ast
import operator
from collections.abc import Callable
from typing import Annotated, Any, Literal, TypedDict

from langchain_core.messages import BaseMessage, HumanMessage
from langgraph.graph import END, START, StateGraph
from pydantic import BaseModel, Field

from agentkit.fakes import RuleChatModel, call_tools, last_human, tool_call

# --- structured outputs -----------------------------------------------------------


class Step(BaseModel):
    tool: Literal["search_docs", "calculator"]
    input: str


class Plan(BaseModel):
    steps: list[Step] = Field(min_length=1, max_length=5)


class Critique(BaseModel):
    passed: bool
    issues: list[str] = Field(default_factory=list)


# --- executor tools (deterministic) -------------------------------------------------

DOCS = {"rates.md": "Canada shipping: 5.00 base plus 4.50 per book."}

_OPS: dict[type, Callable[[Any, Any], Any]] = {
    ast.Add: operator.add, ast.Sub: operator.sub, ast.Mult: operator.mul, ast.Div: operator.truediv,
}


def calculator(expression: str) -> str:
    """Arithmetic via the AST, never eval(): plan text is model output, i.e. untrusted."""

    def ev(node: ast.AST) -> float:
        if isinstance(node, ast.Constant) and type(node.value) in (int, float):  # not bool, a subclass of int
            return node.value
        if isinstance(node, ast.BinOp) and type(node.op) in _OPS:
            return _OPS[type(node.op)](ev(node.left), ev(node.right))
        raise ValueError(f"unsupported expression: {ast.dump(node)[:40]}")

    return f"{ev(ast.parse(expression, mode='eval').body):.2f}"


def search_docs(query: str) -> str:
    hits = [f"{text} [source: {name}]" for name, text in DOCS.items() if "canada" in query.lower()]
    return hits[0] if hits else "no results"


EXECUTORS: dict[str, Callable[[str], str]] = {"search_docs": search_docs, "calculator": calculator}


# --- state --------------------------------------------------------------------------


class PlanState(TypedDict, total=False):
    goal: str
    plan: list[dict[str, str]]
    step_index: int
    results: Annotated[list[str], operator.add]
    draft: str
    critiques: Annotated[list[str], operator.add]
    attempts: int
    max_attempts: int
    status: str


# --- stand-in LLM policies ------------------------------------------------------------


def planner_policy(messages: list[BaseMessage]) -> Any:
    goal = last_human(messages).lower()
    steps = [{"tool": "search_docs", "input": "shipping rates canada"}]
    if "3 books" in goal:
        steps.append({"tool": "calculator", "input": "5 + 3 * 4.5"})
    return call_tools(tool_call("Plan", {"steps": steps}, "plan_1"))


def writer_policy(messages: list[BaseMessage]) -> str:
    """Drafts from the results; only cites the source once a critique asks for it."""
    prompt = last_human(messages)
    total = prompt.split("RESULT calculator: ")[-1].split("\n")[0] if "RESULT calculator" in prompt else "?"
    if "cite" in prompt.lower():
        return f"Shipping 3 books to Canada costs {total} (5.00 base + 3 x 4.50) [source: rates.md]."
    return f"Shipping 3 books to Canada costs {total}."


def stubborn_writer_policy(messages: list[BaseMessage]) -> str:
    return "Shipping is cheap."


def critic_policy(messages: list[BaseMessage]) -> Any:
    draft = last_human(messages).split("DRAFT: ")[-1]
    issues = []
    if "[source:" not in draft:
        issues.append("cite the source document")
    if "18.50" not in draft:
        issues.append("state the computed total 18.50")
    return call_tools(tool_call("Critique", {"passed": not issues, "issues": issues}, "crit"))


# --- graph --------------------------------------------------------------------------


def build_workflow(
    *,
    planner: RuleChatModel | None = None,
    writer: RuleChatModel | None = None,
    critic: RuleChatModel | None = None,
):
    plan_llm = (planner or RuleChatModel(policy=planner_policy, name_tag="planner")).with_structured_output(Plan)
    write_llm = writer or RuleChatModel(policy=writer_policy, name_tag="writer")
    critic_llm = (critic or RuleChatModel(policy=critic_policy, name_tag="critic")).with_structured_output(Critique)

    def plan_node(state: PlanState) -> PlanState:
        plan: Plan = plan_llm.invoke([HumanMessage(state["goal"])])  # type: ignore[assignment]
        return {"plan": [s.model_dump() for s in plan.steps], "step_index": 0}

    def execute_node(state: PlanState) -> PlanState:
        step = state["plan"][state["step_index"]]
        try:
            out = EXECUTORS[step["tool"]](step["input"])
        except Exception as exc:  # noqa: BLE001 - a failed step is a result, the critic sees it
            out = f"ERROR {type(exc).__name__}: {exc}"
        return {"results": [f"RESULT {step['tool']}: {out}"], "step_index": state["step_index"] + 1}

    def after_execute(state: PlanState) -> Literal["executor", "writer"]:
        return "executor" if state["step_index"] < len(state["plan"]) else "writer"

    def write_node(state: PlanState) -> PlanState:
        feedback = state["critiques"][-1] if state.get("critiques") else "none"
        prompt = f"GOAL: {state['goal']}\n" + "\n".join(state["results"]) + f"\nFEEDBACK: {feedback}"
        draft = str(write_llm.invoke([HumanMessage(prompt)]).content)
        return {"draft": draft, "attempts": state.get("attempts", 0) + 1}

    def critic_node(state: PlanState) -> PlanState:
        verdict: Critique = critic_llm.invoke([HumanMessage(f"DRAFT: {state['draft']}")])  # type: ignore[assignment]
        if verdict.passed:
            return {"status": "accepted"}
        update: PlanState = {"critiques": ["; ".join(verdict.issues)]}
        if state["attempts"] >= state.get("max_attempts", 3):
            update["status"] = "budget_exhausted"
        return update

    def after_critic(state: PlanState) -> Literal["writer", "__end__"]:
        return END if state.get("status") else "writer"

    g = StateGraph(PlanState)
    g.add_node("planner", plan_node)
    g.add_node("executor", execute_node)
    g.add_node("writer", write_node)
    g.add_node("critic", critic_node)
    g.add_edge(START, "planner")
    g.add_edge("planner", "executor")
    g.add_conditional_edges("executor", after_execute, ["executor", "writer"])
    g.add_edge("writer", "critic")
    g.add_conditional_edges("critic", after_critic, ["writer", END])
    return g.compile()


def task(goal: str, max_attempts: int = 3) -> PlanState:
    return {"goal": goal, "results": [], "critiques": [], "attempts": 0, "max_attempts": max_attempts}
