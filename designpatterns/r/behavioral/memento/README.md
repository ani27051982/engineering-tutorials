# Memento (R)

**What it is.** Capture an object's state so it can be restored later, without exposing
it. The `Editor` (originator) saves its text and cursor into a `Snapshot` (memento); a
`History` (caretaker) keeps snapshots on a bounded undo stack.

**Why the caretaker cannot read or change a snapshot.** A `Snapshot` keeps its state in a
private field, sealed with a key: `open(key)` returns the state only for the key it was
sealed with. Each `Editor` creates its own key (a fresh environment, which `identical()`
compares by identity) and keeps it private, so only that editor can open its snapshots.
`History` only pushes and pops, R6 objects are locked (no new fields can be added), and a
forged snapshot or another editor's snapshot is refused with `foreign_snapshot_error`.
R6 has no true privacy (`.__enclos_env__` is reachable), so this is a strong convention,
like Python's, rather than a compiler-enforced rule as in Java, Go or Rust.

**When to use it.** Undo, checkpoints, "cancel" in a dialog, rollback of a failed
multi-step change, whenever state must stay private while someone else stores it.

## Trade-offs

| Pros | Cons |
|---|---|
| Exact undo without an inverse for every operation | Each snapshot is a full copy: memory grows with text size and history depth |
| Encapsulation is kept: the caretaker never sees the state | A bounded history forgets the oldest states |
| The caretaker works for any originator | Compare Command, which stores deltas (see `tests/integration/test-memento-command.R`) |

## Rules (match `fixtures/regression/memento.json`)

* `type(s)` inserts at the cursor; positions count characters.
* `move_to(pos)` needs `0 <= pos <= nchar(text)` (`invalid_position_error`).
* `backspace(n)` deletes up to `n` characters before the cursor; `n < 0` raises `invalid_count_error`.
* `History$new(max_size)` needs `max_size >= 1` (`invalid_max_size_error`); `push` drops the
  **oldest** snapshot when full; `pop()` with nothing saved raises `empty_history_error`.

## API

| Name | Purpose |
|---|---|
| `Editor$new()`: `text()`, `cursor()`, `type(s)`, `move_to(pos)`, `backspace(n)`, `save()`, `restore(snapshot)` | Originator |
| `Snapshot` | Sealed memento; `open(key)` is for the owning editor only |
| `History$new(max_size)`: `push(s)`, `pop()`, `size()`, `is_empty()` | Caretaker |

## Usage

```r
e <- Editor$new(); h <- History$new(10)
e$type("Hello")
h$push(e$save())
e$type(" World")
e$restore(h$pop())
e$text()   # "Hello"
```

## Common mistakes

* Giving the snapshot public fields "for tests", so the caretaker starts depending on them.
* Dropping the newest snapshot instead of the oldest when the history is full.
* Restoring without popping, so every undo returns to the same state.
* Using `substr()` positions off by one: R strings are 1-based, the cursor is 0-based.

## How to run

`memento.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/memento/memento.R
```
