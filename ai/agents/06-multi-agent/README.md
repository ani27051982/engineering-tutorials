# 06: Multi-agent: a supervisor and handoffs

Author: Animesh Kumar Dubey

## What it is

A support team: a supervisor routes each question to a shipping or a billing
specialist, and a specialist can hand the conversation straight to the other one.

```
START -> supervisor --Command(goto=...)--> shipping --handoff--> billing
            ^                                  |                    |
            +------------ answered ------------+--------------------+
         supervisor --Command(goto=END)--> END
```

## Why it matters

One agent with twenty tools picks the wrong tool more often and has a longer,
costlier prompt. Specialists with small tool sets and their own prompts are easier
to test and to change. The price is coordination: routing, shared context, and
agents that bounce a user between them.

## How the code works

- **Supervisor**: a node that returns `Command(goto="shipping", update={...})`, so
  routing and state update happen in one return value. Its model picks the route with
  `with_structured_output(Route)`.
- **Specialists**: each is a full `create_agent` graph added as a node (a subgraph). It
  shares the `messages` key with the parent, so it sees the whole conversation, and
  `name=` tags its replies.
- **Handoff**: a tool that returns `Command(goto="billing", graph=Command.PARENT,
  update=...)`: leave my own graph and jump to that node of the parent. The update
  carries the transcript plus a `ToolMessage` answering the handoff call.
- **Hop limit**: `hops` counts transfers of control (supervisor routes and handoffs).
  At `max_hops` a handoff is refused as a normal tool result and the supervisor stops.
- `after_specialist` sends a specialist that *answered* back to the supervisor; one
  that handed off is already routed by its `Command`.
- `refund_gate` lets a caller put an approval in front of the irreversible tool; the
  integration tests plug lesson 05's `interrupt()` in there.

## Gotchas

- **A static edge plus a `Command(goto=...)` schedules both.** `add_edge("shipping",
  "supervisor")` and a handoff to billing ran the supervisor *in parallel* with billing
  and crashed on `hops` (`test_bug_06_static_edge_after_a_specialist...`). Use a
  conditional edge that returns `END` after a handoff.
- **Subgraph state is not the parent's state.** `create_agent`'s default state has no
  `hops`, so `InjectedState` read 0 and the hop limit never fired. Give specialists a
  `state_schema` that includes the keys their tools need.
- **A handoff must answer its own tool call.** Without the `ToolMessage` in the
  `Command` update, the parent transcript ends with a dangling tool call. The same happens
  to any *other* call of that turn, whose result is lost when the handoff leaves the
  subgraph, so `make_handoff` refuses a handoff that is not the only call of its turn
  (`test_bug_06_handoff_next_to_another_call...`).
- **Route on the current turn only.** On a checkpointed thread, answers to earlier
  questions are still in `messages`; a supervisor that looks at the whole thread ends
  every follow-up at once (`test_bug_06_supervisor_ended_every_follow_up_turn`).
- **Reset per-turn counters in each turn's input.** `hops` would otherwise carry
  over across turns on the same thread.
- **`destinations=` and a conditional edge to the same node** break `get_graph()` in
  langgraph 1.3.4 (`TypeError` while sorting edges). Declare each target once.
- **Unique tool call ids across agents.** All agents write into one transcript.

## How to run

```bash
cd ai/agents
PYTHONPATH=.:06-multi-agent python -m multi_agent.demo
python -m pytest tests/unit/test_06_multi_agent.py tests/integration/test_team_with_approval_and_memory.py
```
