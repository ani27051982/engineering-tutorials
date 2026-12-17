# Memento (Rust)

**Concept.** Capture an object's state so it can be restored later, without
exposing that state. The `Editor` (originator) saves its text and cursor
into a `Snapshot` (memento); a `History<S>` (caretaker) keeps snapshots on a
bounded undo stack.

Rules (`fixtures/regression/memento.json`, contract in
`designpatterns/contracts/gof2.md`): `type_text` inserts at the cursor (`type`
is a keyword); `move_to(pos)` needs `pos <= len`; `backspace(n)` deletes up to
`n` characters before the cursor; positions count characters, not bytes.
`History::new(0)` fails; `push` drops the **oldest** snapshot when full; `pop`
on an empty history is `Err(MementoError::EmptyHistory)` (restoring with
nothing saved is an error); restoring another editor's snapshot is
`Err(MementoError::ForeignSnapshot)`.

**Why the caretaker cannot read or change a snapshot.** `Snapshot`'s fields
are private to the `memento` module, it has no getters, and its `Debug`
prints only `Snapshot`. Code outside the module, including any caretaker you
write, simply has no way to reach its contents. `History<S>` is generic with
no trait bound, so even inside the module it cannot touch what it stores; it
can only push and pop. A snapshot owns a copy of the text, so later edits
never change it, and it carries its editor's id so it cannot be restored
into a different editor.

**When to use.** Undo, checkpoints, "cancel" in a dialog, rollback of a failed
multi-step change, whenever the state must stay private while someone else
stores it.

## Trade-offs

* Pro: exact undo without breaking encapsulation and without writing an
  inverse for every operation.
* Con: each snapshot is a full copy (memory grows with document size and
  history depth); a bounded history forgets the oldest states.
* Compare with the Command lesson, which stores only deltas and must compute
  inverses. The integration test `memento_command.rs` combines both: the
  command `History<R>` runs commands whose undo restores a snapshot.
* Rust: `backspace` takes a `usize`, so a negative count cannot be passed;
  `count_from(i64)` turns a signed input into `MementoError::NegativeCount`.

## API

| Item | Meaning |
|---|---|
| `Editor::{new, text, cursor, type_text, move_to, backspace, save, restore}` | originator; `move_to` and `restore` return `Result<(), MementoError>` |
| `Snapshot` | opaque memento (`Clone`, `Debug` hides contents) |
| `History::<S>::{new(max_size), push, pop, size, is_empty}` | caretaker |
| `count_from(i64) -> Result<usize, MementoError>` | signed count check |
| `MementoError::{InvalidPosition, NegativeCount, ForeignSnapshot, EmptyHistory, InvalidMaxSize}` | errors |

## Usage

```rust
use designpatterns::behavioral::memento::{Editor, History, Snapshot};

let mut editor = Editor::new();
let mut history: History<Snapshot> = History::new(10).unwrap();
editor.type_text("Hello");
history.push(editor.save());
editor.type_text(" World");
editor.restore(&history.pop().unwrap()).unwrap();
assert_eq!(editor.text(), "Hello");
```

## Common mistakes

* Adding getters to the snapshot "for tests", so the caretaker starts depending on its contents.
* Storing a reference to the live state instead of a copy.
* Dropping the newest snapshot instead of the oldest when the history is full.
* Restoring without popping, so every undo returns to the same state.
* Counting bytes instead of characters when moving the cursor.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_memento
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
