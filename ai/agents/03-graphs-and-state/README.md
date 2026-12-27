# 03: Graphs and state

Author: Animesh Kumar Dubey

## What it is

A ticket-triage `StateGraph` that uses every core feature once:

```
START -> classify --(route)--> refund_start -> check_order  -+-> decide -> END
                     |                     +-> check_policy -+
                     |--(Send x 3)--> search (one task per source) -> summarize -> END
                     +--> escalate -> END
```

## Why it matters

Prebuilt agents cover the common loop. Anything else (triage, pipelines with a
model in some steps, fan-out research, approval gates) is a graph you design. The
state schema and its reducers decide whether parallel work merges correctly or
fails at run time.

## How the code works

- **State** (`TriageState`) is a `TypedDict`; each key is a channel with a merge rule:
  - `category: str`: no reducer, last write wins;
  - `findings: Annotated[list[str], operator.add]`: parallel nodes append;
  - `messages: Annotated[list, add_messages]`: append, replace by id, delete with
    `RemoveMessage`;
  - `scores: Annotated[dict, merge_max]`: a custom reducer, any pure `(old, new)`
    function.
- **Nodes** take the state and return a *partial* update.
- **Conditional routing**: `add_conditional_edges("classify", route, [...])`. The
  router returns a node name, or a list of `Send` packets.
- **Parallel branches**: two plain edges out of `refund_start` run `check_order` and
  `check_policy` in the same superstep; `add_edge(["check_order", "check_policy"],
  "decide")` is a join that waits for both.
- **Map-reduce**: `Send("search", {"source": s, "query": q})` starts one `search`
  task per source, each with its own private input (not the whole state).
- `classify` calls a (fake) chat model; swap in any model through `build_graph(classifier=...)`.

## Gotchas

- **Two parallel writes to a key without a reducer raise `InvalidUpdateError`.**
  LangGraph refuses to guess which value wins (`build_conflicting_graph`).
- **Reducers must be order-independent** for parallel writers. `operator.add` keeps
  a deterministic order (task order), but your logic should not depend on it.
- **`add_messages` replaces by id.** Re-sending a message with an existing id edits
  history instead of appending; that is a feature (lesson 04 forks with it) and a
  trap if ids collide.
- **A join (`add_edge([a, b], c)`) waits for all sources**; two separate edges
  `a -> c` and `b -> c` would run `c` as soon as either finishes, in the same step if
  both finish together.
- **Loops need an exit.** Every run has a `recursion_limit`; hitting it raises
  `GraphRecursionError` (`build_runaway_graph`). The default was 25 supersteps before
  LangGraph 1.0.6 and is 10,007 in 1.3.4, so a loop that calls a model can now make
  thousands of paid calls before it stops. Set a small limit per run in the config, and
  never rely on it as the normal stop.
- **List every target in `path_map`.** Without it the drawn graph and some tooling
  cannot know where a router may go.

## How to run

```bash
cd ai/agents
PYTHONPATH=.:03-graphs-and-state python -m graphs_state.demo
python -m pytest tests/unit/test_03_graphs_and_state.py
```

To see the graph: `build_graph().get_graph().draw_mermaid()`.
