# Command (Go)

**What it is.** Each action is an object with `Execute()` and `Undo()`. An
invoker (`History`) runs commands and keeps undo and redo stacks without
knowing what the commands do. `Editor` uses it for append and delete on text;
the integration tests reuse the same `History` to drive an order state machine.

**When to use it.** Undo/redo, queuing or logging operations, macros,
transactional "do then maybe revert" workflows.

## Behaviour (matches `fixtures/regression/command.json`)

* A new command clears the redo stack.
* Undo or redo with nothing to undo/redo is a silent no-op.
* `delete(n)` with `n` larger than the text deletes everything, and undo puts
  back exactly what was removed (the command saves it during `Execute`).
* A command whose `Execute` fails is not recorded.

## Trade-offs

* Pro: the invoker is generic; adding an operation is adding a type.
* Con: every command must implement a correct inverse, which is easy for
  append and harder for real operations. Storing snapshots (the Memento
  pattern) is the alternative when inverses are hard; the state integration
  test does that.
* Memory: history grows without limit here; real editors cap it.

## API

```go
type Command interface { Execute() error; Undo() error }
type History struct{ ... }  // zero value ready to use
func (h *History) Execute(c Command) error
func (h *History) Undo() error
func (h *History) Redo() error
func (h *History) CanUndo() bool
func (h *History) CanRedo() bool
func NewAppend(buf *TextBuffer, text string) Command
func NewDelete(buf *TextBuffer, n int) (Command, error)   // ErrNegativeCount
func NewEditor() *Editor  // Append, Delete, Undo, Redo, Text
```

## Usage

```go
e := command.NewEditor()
e.Append("Hello")
e.Append(" World")
e.Undo()            // "Hello"
e.Redo()            // "Hello World"
```

## Common mistakes

* Forgetting to clear redo after a new command (redo then resurrects text
  that no longer fits).
* Computing what to restore in `Undo` instead of remembering it in `Execute`.
* Slicing strings by bytes when deleting characters (breaks UTF-8).
