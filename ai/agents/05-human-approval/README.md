# 05: Human approval before risky tools

Author: Animesh Kumar Dubey

## What it is

A support agent that may look up orders freely but must get a person's decision
before `issue_refund` or `send_email` runs. The pause is LangGraph's `interrupt()`;
the answer comes back with `Command(resume=...)`.

```
START -> agent --(tool calls?)--> review --> run_tools --> agent
           +--(no tool calls)--> END
```

## Why it matters

Refunds, emails, deletes and payments cannot be undone. An approval gate is the
simplest control that lets an agent prepare the action while a person keeps the
decision, and it doubles as an audit trail.

## How the code works

- `review` calls `interrupt(payload, response_schema=Decision)` once per risky call.
  The first time, `interrupt()` raises: the run stops, the state is checkpointed, and
  the caller gets the payload in `result.interrupts` (with `invoke(..., version="v2")`).
- The caller resumes with `graph.invoke(Command(resume={"type": "approve"}), same_config,
  version="v2")`. `Decision` is a Pydantic model, so the resume value is validated, and
  the interrupt carries its JSON Schema (`response_schema`) for a reviewer UI.
- Decisions: `approve`; `edit` (new arguments; the AI message is replaced by id so
  the transcript shows what actually ran); `reject` (the tool is skipped and the
  model receives an error tool message with the reason).
- `run_tools` does the irreversible work, after every decision is in. Each call sends an
  idempotency key (thread id plus tool call id). A failing tool becomes an error result, and the
  risky calls after it in the same turn are not run: no "your refund is on its way" without a refund.
- `RISKY` is every tool that is not listed in `READ_ONLY`, so a new tool asks first until
  somebody decides that it is harmless.
- `prebuilt.py` shows the same gate with `HumanInTheLoopMiddleware` on a
  `create_agent` agent: one batched interrupt per model turn, resumed with
  `{"decisions": [...]}`.

## Gotchas

- **The interrupted node re-runs from its first line on resume.** Anything before
  `interrupt()` executes again for every resume; `REVIEW_ENTRIES` proves it (4 entries
  for 2 approvals). Never send a notification or charge a card before an interrupt.
- **A later node is not "exactly once".** LangGraph saves a node's result when the node
  ends. If the process dies after the refund and before the email, resuming runs the node
  again, and so does replaying an older checkpoint (lesson 04). The idempotency key makes
  the second refund a no-op (`test_bug_05_a_crash_between_two_tools_refunded_twice`). The service
  that pays must check the key, as payment APIs do. A list of finished refunds in your own
  database leaves the same gap: the process can die between the payment and your entry.
- **A timeout is not a failure.** The refund may have been paid. If the model were told "failed", it
  would ask again with a new tool call id, so a new key, and the customer could be paid twice.
  `run_tools` lets a `TimeoutError` or `ConnectionError` out instead: `graph.invoke(None, same_config)`
  repeats the node with the same keys.
- **Several interrupts in one node are matched by order.** Do not make their number
  or order depend on time, randomness or a fresh API read.
- **Interrupts need a checkpointer** and the same `thread_id` to resume.
- **An invalid resume value raises `ValidationError` and saves nothing**, so the same
  interrupt can be answered again (`is_invalid_resume(exc)` identifies it).
- **Keep results in call order.** Writing rejections early and results later put the
  second call's message before the first (`test_bug_05_tool_results_follow_call_order...`).
- **Edits need validation too.** An `edit` without arguments is refused, not treated as an
  approval. Edited arguments are checked by the tool's schema when it runs (a wrong type
  comes back as an error result), and lesson 08's policies apply.
- **`interrupt_before=[...]` at compile time is a debugging breakpoint**, not an
  approval flow: it cannot carry a payload or a typed answer.

## How to run

```bash
cd ai/agents
PYTHONPATH=.:05-human-approval python -m human_approval.demo
python -m pytest tests/unit/test_05_human_approval.py
```
