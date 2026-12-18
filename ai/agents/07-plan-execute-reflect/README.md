# 07: Plan, execute, reflect

Author: Animesh Kumar Dubey

## What it is

A workflow that plans first, runs the plan step by step, drafts an answer, and lets
a critic send the draft back for another attempt, within a retry budget.

```
START -> planner -> executor --(steps left)--> executor
                       +--(plan done)--> writer -> critic --(passed)--> END
                                           ^          +--(failed, budget left)--> writer
                                           +----------+--(failed, budget spent)--> END
```

## Why it matters

A ReAct agent decides one step at a time and calls the model before every step. A
plan-and-execute agent makes one planning call, runs cheap deterministic steps, and
produces a plan you can inspect, approve or cache before anything runs. Reflection
catches what a single pass misses (here, a missing citation), but every retry costs a
model call, so it needs a budget.

## How the code works

- `Plan` and `Critique` are Pydantic models; the planner and critic models are called
  through `with_structured_output(...)`, so their output is validated. A plan naming a
  tool outside `Literal["search_docs", "calculator"]` is rejected before anything runs.
- `executor` runs one step per visit and loops on a conditional edge. A failing step
  is recorded as an `ERROR ...` result, not raised; the critic sees it.
- `writer` drafts from the results and the last critique.
- `critic` returns `passed` and `issues`. Failed with budget left: back to `writer`.
  Failed with `attempts >= max_attempts`: stop with `status="budget_exhausted"`.
- `calculator` evaluates arithmetic by walking the AST and allowing only numbers and
  `+ - * /`. Never `eval()` text produced by a model.

The demo shows a run accepted on the second attempt, and a writer that never fixes
its draft stopped by the budget.

## Gotchas

- **Reflection without a budget loops forever** when the critic can never be
  satisfied. Always have a terminal state that is not "passed".
- **The critic is a model too.** It can be wrong, lenient or too strict. Back it with
  deterministic checks where you can (numbers present, citations present).
- **Plans go stale.** If a step fails or reveals something new, a real system replans;
  this lesson records the failure and lets the critic reject the result.
- **Validate the plan, not just the answer.** The plan is model output and decides
  which tools run; lesson 08's allow-list can vet each step before execution (see
  `integration/test_lessons_together.py`).
- **Feedback must reach the writer.** The writer's prompt includes the last critique;
  forgetting it gives N identical drafts.

## How to run

```bash
cd ai/agents
PYTHONPATH=.:07-plan-execute-reflect python -m plan_execute.demo
python -m pytest tests/unit/test_07_plan_execute_reflect.py
```
