# Memento (Node.js)

**What it is.** Capture an object's state so it can be restored later,
without exposing that state. The `Editor` (originator) saves text and cursor
into an opaque `Snapshot` (memento); `History` (caretaker) keeps a bounded
undo stack of snapshots but cannot read or change them.

Behaviour matches `fixtures/regression/memento.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

| Role | Code |
|---|---|
| Originator | `Editor`: `save()`, `restore(snapshot)` |
| Memento | `Snapshot`: frozen, no own properties |
| Caretaker | `History`: `push`, `pop`, bounded |

- `save()` stores `{owner, text, cursor}` in a module-private `WeakMap`
  keyed by a new, frozen `Snapshot`. Strings are immutable, so later edits
  never reach a saved snapshot.
- `restore(snapshot)` looks the state up again; a snapshot from another
  editor (or a `new Snapshot()` made by hand) throws `RangeError`.
- `new History(maxSize)` drops the **oldest** snapshot when a push would
  exceed `maxSize`; `pop()` on an empty history throws `EmptyHistoryError`.

**Why the caretaker cannot read the snapshot.** The state is not on the
snapshot at all: `Object.keys(snapshot)` is empty and `JSON.stringify` shows
`{}`. It lives in a `WeakMap` that only this module can reach, so no other
code can read or change it, and the `WeakMap` lets a dropped snapshot be
garbage-collected with its state. `History` itself only pushes and pops.
(Private `#fields` would also work, but only the class that declares them
can read them; the `WeakMap` lets `Editor` read what `Snapshot` holds.)

## When to use it

- Undo/redo, checkpoints, "cancel" in a dialog, rollback of a failed step.
- When exposing the fields needed for a copy would break encapsulation.

## Trade-offs

| Pro | Con |
|---|---|
| Undo without exposing internals | Memory grows with history length × state size |
| The originator stays the only one that understands its state | Large states need incremental or structural-sharing snapshots |
| The caretaker is generic | State holding objects must be deep-copied (`structuredClone`) |

The Command pattern stores deltas instead of whole states; the integration
tests combine the two.

## API

| Member | Description |
|---|---|
| `new Editor()` | `text()`, `cursor()`, `type(s)`, `moveTo(pos)`, `backspace(n)` |
| `save()` / `restore(snapshot)` | foreign snapshot → `RangeError` |
| `moveTo` / `backspace` errors | `pos` outside `0..length` or `n < 0` → `RangeError` |
| `new History(maxSize)` | `push(s)`, `pop()`, `size()`, `isEmpty()`; `maxSize < 1` → `RangeError`; empty `pop` → `EmptyHistoryError` |

## Usage

```js
const editor = new Editor();
const history = new History(20);
editor.type('Hello');
history.push(editor.save());
editor.type(' World');
editor.restore(history.pop());
editor.text(); // 'Hello'
```

## Common mistakes

- Letting the caretaker inspect or edit snapshots.
- Saving a reference to a mutable array or object instead of a copy.
- Dropping the newest snapshot when the history is full.
- Restoring a snapshot into the wrong editor.

## How to run

`editor-memento.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/memento/editor-memento.js
```
