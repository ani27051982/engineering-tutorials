# Command (Node.js)

**What it is.** Each action is an object with `execute()` and `undo()`.
An invoker runs commands and keeps undo/redo stacks without knowing what the
commands do. Here: `TextEditor` (receiver), `AppendCommand` and
`DeleteCommand` (commands), `CommandHistory` (invoker).

**When to use it.** Undo/redo, queues of work, macros, audit logs, or any
time an action must be stored and run later.

## Rules (match `fixtures/regression/command.json`)

- Executing a new command clears the redo stack.
- Undo or redo with an empty stack is a no-op (returns `false`).
- A command that throws during undo or redo stays where it was, so the call can
  be repeated.
- `delete(n)` with `n` larger than the text clears it; undo restores exactly
  what was removed (the command remembers it).

## Trade-offs

- **Pro:** undo logic sits next to the action it reverts.
- **Pro:** the invoker is generic: the integration tests reuse
  `CommandHistory` to drive the order state machine.
- **Con:** one class per action; undo must be written carefully for every
  command (or use snapshots, which cost memory).

## API

| Member | Description |
|---|---|
| `new TextEditor(text?)` | `text`, `append(s)`, `deleteLast(n)` → removed text |
| `new AppendCommand(editor, text)` | |
| `new DeleteCommand(editor, count)` | negative count → `RangeError` |
| `history.execute(cmd)` | runs and records; a throwing command is not recorded |
| `history.undo()` / `history.redo()` | `true` if something happened |
| `history.canUndo` / `history.canRedo` | |

## Usage

```js
const editor = new TextEditor();
const history = new CommandHistory();
history.execute(new AppendCommand(editor, 'Hello'));
history.execute(new DeleteCommand(editor, 2));
history.undo(); // editor.text === 'Hello'
```

## Common mistakes

- Undoing a delete by re-inserting `count` characters instead of what was
  actually removed.
- Keeping the redo stack after a new command (history "forks").
- Recording a command whose `execute` threw.

## How to run

`text-editor.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/command/text-editor.js
```
