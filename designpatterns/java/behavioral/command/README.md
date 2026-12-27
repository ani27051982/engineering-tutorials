# Command

Package `behavioral.command` · tests: `tests/unit/behavioral/command/`, plus the integration and regression suites.

## How to run

`CommandHistory.java` has a `main` that runs this lesson on a small example and prints one line per step: edits are command objects, so the history can undo and redo them in order; a new command clears the redo stack; undo on an empty history returns false; an invalid command is rejected before it is recorded.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.command.CommandHistory
# or without make:
mvn -q compile && java -cp target/classes behavioral.command.CommandHistory
```

## Concept
Turns each action into an object with `execute()` and `undo()`, so actions can be queued, logged, undone and redone. `TextEditor` is the receiver, `AppendCommand` and `DeleteCommand` the commands, and `CommandHistory` the invoker with undo and redo stacks. Behaviour matches `command.json`.

## When to use it
- Undo/redo, macros, transactional scripts.
- Queuing or scheduling work, or sending it to another thread or process.

## Trade-offs
| Pro | Con |
|---|---|
| Undo/redo without the receiver knowing about history | One class per action |
| Commands can be stored, logged and replayed | Each command must capture enough state to undo exactly |

Rules: a new command clears the redo stack; undo/redo on an empty stack is a no-op; a command whose `execute()` throws is not recorded, and one whose `undo()` or `redo()` throws stays where it was, so the call can be repeated. `DeleteCommand` stores the text it actually removed, because deleting 10 characters from "abc" removes only 3.

Alternative: store a snapshot (memento) of the receiver before each command. Simpler, but memory grows with document size; the command approach stores only the delta.

## API
| Member | Meaning |
|---|---|
| `Command` | `execute()`, `undo()` |
| `TextEditor` | `text()`, `append(s)`, `deleteLast(n)` returns removed text |
| `AppendCommand(editor, text)`, `DeleteCommand(editor, n)` | negative n: `IllegalArgumentException` |
| `CommandHistory` | `execute(cmd)`, `undo()`, `redo()` (return false when empty), `canUndo()`, `canRedo()` |

## Usage
```java
TextEditor editor = new TextEditor();
CommandHistory history = new CommandHistory();
history.execute(new AppendCommand(editor, "Hello"));
history.execute(new DeleteCommand(editor, 2));
history.undo(); // "Hello"
```

## Common mistakes
- Forgetting to clear the redo stack on a new command (redo then applies to the wrong state).
- Pushing onto the undo stack before `execute()` succeeds.
- Undo that recomputes instead of restoring (delete n on a shorter text).
