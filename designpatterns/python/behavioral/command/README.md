# Command

**Wrap an action in an object, so it can be stored, undone and redone.**
`AppendCommand` and `DeleteCommand` act on a `TextEditor`; `CommandHistory`
runs them and keeps an undo stack and a redo stack.

Behaviour matches `fixtures/regression/command.json`.

## Roles

| Role | Class |
|---|---|
| Receiver (does the work) | `TextEditor` |
| Command (one undoable action) | `AppendCommand`, `DeleteCommand` |
| Invoker (runs and remembers) | `CommandHistory` |

## Rules

- `execute(cmd)` runs the command, pushes it on the undo stack and **clears
  the redo stack**: after a new edit, "redo" would replay onto a different past.
- `undo()` / `redo()` on an empty stack do nothing and return `False`.
- A command whose `execute` raises is not recorded and does not clear redo.
- A command that raises during `undo` or `redo` stays where it was, so the call
  can be repeated.
- `DeleteCommand(n)` with `n` larger than the text deletes everything, and
  undo restores exactly what was removed.

## When to use

- Undo/redo, macro recording, queued or scheduled jobs, audit logs of actions.

## Trade-offs

- Pro: the invoker is generic. The integration tests reuse `CommandHistory`
  unchanged on the order state machine.
- Con: every action needs a class (or at least an object with two methods).
- Alternative: store snapshots of the whole state (memento). Simpler, but
  memory grows with document size times history length; commands store only
  the delta.

## API

| Member | Meaning |
|---|---|
| `Command` | Protocol: `execute()`, `undo()` |
| `TextEditor(text="")` | `text`, `insert_at_end(s)`, `delete_from_end(n) -> removed` |
| `AppendCommand(editor, s)` / `DeleteCommand(editor, n)` | `n < 0` -> `ValueError` |
| `CommandHistory` | `execute(cmd)`, `undo() -> bool`, `redo() -> bool`, `can_undo()`, `can_redo()` |

## Usage

```python
from behavioral.command import AppendCommand, CommandHistory, TextEditor

editor, history = TextEditor(), CommandHistory()
history.execute(AppendCommand(editor, "Hello"))
history.execute(AppendCommand(editor, " World"))
history.undo()
assert editor.text == "Hello"
history.redo()
assert editor.text == "Hello World"
```

## Common mistakes

- Not clearing the redo stack on a new command.
- Undoing a delete by re-inserting `n` characters instead of the text that was
  actually removed (wrong when `n` exceeded the length).
- Recording a command before it succeeded, so undo "reverses" something that
  never happened.

## How to run

The `main()` at the end of [editor.py](editor.py) is a runnable demo (append
and delete as command objects, then undo and redo them); run it from the
language folder:

```bash
cd designpatterns/python
python3 -m behavioral.command.editor
```
