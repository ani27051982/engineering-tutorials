# Memento

**Capture an object's state so it can be restored later, without exposing
that state.** The `Editor` (originator) saves its text and cursor into an
opaque `Snapshot` (memento); `History` (caretaker) keeps a bounded undo
stack of snapshots but cannot read or change them.

Behaviour matches `fixtures/regression/memento.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

| Role | Class |
|---|---|
| Originator | `Editor`: creates snapshots of itself and restores them |
| Memento | `Snapshot`: opaque and immutable |
| Caretaker | `History[S]`: push, pop, bounded size |

- `editor.save()` returns a `Snapshot` of text and cursor. Strings are
  immutable, so later edits never reach a saved snapshot.
- `editor.restore(snapshot)` puts both back; a snapshot from another editor
  raises `ValueError`.
- `History(max_size)` drops the **oldest** snapshot when a push would exceed
  `max_size` (a `deque(maxlen=...)` does exactly that). `pop()` on an empty
  history raises `EmptyHistoryError`: restoring with nothing saved is an error.

**Why the caretaker cannot read the snapshot.** `History` is generic over the
item type and only appends and pops; it never calls anything on a snapshot.
The `Snapshot` itself has no public attributes: its single slot is
name-mangled (`__state`), `__setattr__`/`__delattr__` raise, and `repr` hides
the contents. Only the module-private `_state_of` reads it, and only `Editor`
calls that. Python cannot enforce privacy, so this is a convention made
explicit rather than a wall; Java, Go and Rust enforce it with the compiler.

## When to use it

- Undo/redo, checkpoints, "cancel" in a dialog, rolling back a failed step.
- When exposing the fields needed for a copy would break encapsulation.

## Trade-offs

| Pro | Con |
|---|---|
| Undo without exposing internals | Each snapshot copies the state: memory grows with history length × state size |
| Originator stays the only one that understands its state | Large objects need incremental or copy-on-write snapshots |
| Caretaker is generic and reusable | Snapshots of objects with references must deep-copy them |

The Command pattern is the alternative that stores deltas instead of whole
states; the integration tests combine the two.

## API

| Member | Meaning |
|---|---|
| `Editor()` | `text()`, `cursor()`, `type(s)`, `move_to(pos)`, `backspace(n)` |
| `Editor.save() -> Snapshot` / `restore(snapshot)` | foreign snapshot → `ValueError` |
| `move_to` / `backspace` errors | `pos` outside `0..len(text)` or `n < 0` → `ValueError` |
| `History(max_size)` | `push(s)`, `pop() -> s`, `size()`, `is_empty()`; `max_size < 1` → `ValueError`; empty `pop` → `EmptyHistoryError` |

## Usage

```python
from behavioral.memento import Editor, History, Snapshot

editor, history = Editor(), History[Snapshot](max_size=20)
editor.type("Hello")
history.push(editor.save())
editor.type(" World")
editor.restore(history.pop())
assert editor.text() == "Hello"
```

## Common mistakes

- Letting the caretaker inspect or edit snapshots ("just read the text").
- Storing a reference to mutable state (a list, a buffer) instead of a copy.
- Dropping the newest snapshot when the history is full.
- Restoring a snapshot into the wrong originator.

## How to run

The `main()` at the end of [editor.py](editor.py) is a runnable demo (save
snapshots into a bounded History, undo edits, and the error paths); run it from
the language folder:

```bash
cd designpatterns/python
python3 -m behavioral.memento.editor
```
