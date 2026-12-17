# Command (Rust)

**Concept.** Turn each action into an object that can `execute` and `undo`
itself. A `History` keeps an undo stack and a redo stack; a `TextEditor`
uses it for `append` and `delete(n)`.

Rules (`fixtures/regression/command.json`): a new command clears the redo
stack; undo/redo on an empty stack is a no-op; `delete(n)` removes at most
the whole text.

**When to use.** Undo/redo, macro recording, queues of work, transactional
"do it later" operations.

## Trade-offs

* Pro: undo logic lives next to the action; history, logging and replay come for free.
* Con: every action needs an inverse; commands must store enough to undo
  (`DeleteCommand` keeps the deleted text). An alternative is snapshotting the
  whole state (memento), simpler but more memory.
* `History<R>` is generic over the receiver, so the integration tests reuse it
  unchanged to drive the order state machine.

## API

| Item | Meaning |
|---|---|
| `trait Command<R> { execute(&mut R) -> Result<(), CommandError>, undo(&mut R), label() }` | command interface |
| `History::<R>::{new, execute, undo, redo, can_undo, can_redo}` | undo/redo stacks |
| `AppendCommand::new(text)`, `DeleteCommand::new(n)` | text commands |
| `TextEditor::{new, text, append, delete, undo, redo, run, can_undo, can_redo}` | ready-made editor |

## Usage

```rust
use designpatterns::behavioral::command::TextEditor;

let mut ed = TextEditor::new();
ed.append("Hello");
ed.append(" World");
ed.undo();            // "Hello"
ed.redo();            // "Hello World"
ed.delete(6);         // "Hello"
```

## Common mistakes

* Not clearing the redo stack after a new command.
* Undo that recomputes instead of restoring (e.g. deleting "n characters" again instead of re-inserting what was removed).
* Recording a command that failed.
* Deleting by bytes in UTF-8 text (`"é"` is two bytes); this module counts characters.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_command
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
