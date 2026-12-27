# Command (R)

**What it is.** Each request becomes an object with `execute()` and `undo()`.
`AppendCommand` and `DeleteCommand` act on a `TextEditor`; `CommandHistory` (the invoker)
runs them and keeps undo and redo stacks.

**When to use it.** Undo/redo, queues of work, macros, audit logs, or anywhere you want to
treat "an action" as data. The history is generic: the integration tests reuse it to undo
order state transitions.

## Trade-offs

| Pros | Cons |
|---|---|
| Undo/redo with no knowledge of the receiver in the invoker | One class per action |
| Actions can be logged, queued, replayed | Each command must store enough to undo itself |

## Rules (match `fixtures/regression/command.json`)

* Executing a new command clears the redo stack (history has branched).
* `undo()`/`redo()` with an empty stack is a silent no-op (returns `FALSE` invisibly).
* `DeleteCommand` remembers what it actually removed (maybe fewer than `n` characters),
  because undo must restore exactly that text.
* A command whose `execute()` fails is not recorded. One that fails during `undo()` or
  `redo()` stays where it was, so the call can be repeated.

## API

| Name | Purpose |
|---|---|
| `TextEditor$new()`: field `text`, `append(s)`, `delete_last(n)` | Receiver |
| `Command` | Interface: `execute()`, `undo()` |
| `AppendCommand$new(editor, text)`, `DeleteCommand$new(editor, n)` | Concrete commands |
| `CommandHistory$new()`: `execute(cmd)`, `undo()`, `redo()`, `can_undo()`, `can_redo()` | Invoker |

## Usage

```r
ed <- TextEditor$new(); h <- CommandHistory$new()
h$execute(AppendCommand$new(ed, "Hello"))
h$execute(DeleteCommand$new(ed, 2))
h$undo(); ed$text   # "Hello"
```

## Common mistakes

* Undoing `delete(n)` by re-adding `n` characters you never stored.
* Forgetting to clear redo on a new command (redo then applies to the wrong text).
* Recording a command before it has executed successfully.

## How to run

`command.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/command/command.R
```
