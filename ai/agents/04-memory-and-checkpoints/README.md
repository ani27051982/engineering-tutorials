# 04: Memory, checkpoints and time travel

Author: Animesh Kumar Dubey

## What it is

`graph.compile(checkpointer=InMemorySaver())` makes LangGraph save a checkpoint (all
channel values plus what runs next) after every step, keyed by
`config["configurable"]["thread_id"]`. That one setting gives you conversation
memory, resumable runs, a full history, and replay or fork from any past step.

## Why it matters

Agents run for many turns and sometimes for days (waiting for a human, lesson 05).
The process that started a run is often not the one that finishes it. Checkpoints
are what make that safe, and history is how you debug "why did the agent do that
three steps ago".

## How the code works

`memory_checkpoints/chat.py` builds a one-node chat graph over `MessagesState`. The
fake model can only "remember" what is in the messages it receives, so any memory
you see comes from the checkpointer. `demo.py` walks through:

1. **Memory**: the second turn sends only the new message; the earlier ones are
   loaded from the thread's last checkpoint.
2. **Isolation**: another `thread_id` starts empty.
3. **Restart**: a brand-new graph object over the same saver continues the thread.
4. **History**: `get_state_history(config)` lists checkpoints newest first. Step -1
   (`source="input"`) is the empty start; each turn adds an `input` checkpoint and one
   `loop` checkpoint per step.
5. **Replay**: `invoke(None, config_with_checkpoint_id)` re-runs everything after
   that checkpoint. Nodes execute again (the model is called again).
6. **Fork**: `update_state(old_config, values)` writes a new checkpoint whose parent
   is the old one (`source="update"`), then `invoke(None, fork_config)` continues
   from it. The demo changes "Ada" to "Grace" in the first message.
7. **Bounded memory**: `build_chat(keep_last=2)` deletes older messages with
   `RemoveMessage` so the thread cannot outgrow the context window.

## Gotchas

- **No checkpointer, no memory.** Passing a `thread_id` to a graph compiled without
  one is silently ignored (`test_without_checkpointer_a_thread_id_does_nothing`).
- **History is append-only.** Replay and fork never delete; they add branches on the
  same thread, and "latest state" becomes the newest branch. Show users which branch
  they are on.
- **Replay re-executes side effects.** Everything after the chosen checkpoint runs
  again, tools included. Make tools idempotent or fork past them.
- **Forking goes through the reducer.** `update_state` with a message that lacks the
  original id *appends* a second message instead of replacing the first
  (`test_bug_04_fork_without_the_original_message_id_appends_instead_of_replacing`).
- **InMemorySaver is for tests.** It lives in one process and is lost on restart. Use
  a durable saver (for example `langgraph-checkpoint-postgres`) in production; the
  graph code does not change.
- **Checkpoints store everything in state.** Keep secrets and large blobs out of
  state, or they end up in the checkpoint store.
- **Unbounded threads get expensive.** Every turn resends the whole history. Trim,
  summarise, or move facts to a long-term store.

## How to run

```bash
cd ai/agents
PYTHONPATH=.:04-memory-and-checkpoints python -m memory_checkpoints.demo
python -m pytest tests/unit/test_04_memory_and_checkpoints.py
```
