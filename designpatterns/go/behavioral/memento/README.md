# Memento (Go)

**What it is.** Capture an object's state so it can be restored later,
without exposing that state. The `Editor` (originator) saves text and cursor
into an opaque `Snapshot` (memento); `History[S]` (caretaker) keeps a bounded
undo stack but cannot read or change what it stores.

Behaviour matches `fixtures/regression/memento.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

* `Save()` returns a `Snapshot` value holding the owner, the text (a Go
  string, immutable) and the cursor. `Restore(s)` puts them back; a snapshot
  from another editor, or a zero `Snapshot{}`, returns `ErrForeignSnapshot`.
* Positions count runes, so `"café"` has length 4.
* `NewHistory[S](maxSize)` keeps at most `maxSize` items; `Push` drops the
  **oldest** when full, `Pop` returns the newest or `ErrEmptyHistory`.

**Why the caretaker cannot read the snapshot.** `Snapshot`'s fields are
unexported, so code outside the `memento` package cannot name them: the
compiler rejects `s.text`. Go's privacy is per package, though, so a
caretaker written inside this package could still peek. `History` is
therefore generic over `S`: it has no idea what an `S` is and can only store
and return it.

## When to use it

* Undo/redo, checkpoints, "cancel" in a dialog, rollback of a failed step.
* When exporting the fields needed for a copy would break encapsulation.

## Trade-offs

* Pro: undo without exposing internals; the caretaker is reusable.
* Con: each snapshot copies the state, so memory grows with history length ×
  state size; state holding slices or maps must be deep-copied (a snapshot
  that stores the editor's `[]rune` would alias it).
* The Command pattern stores deltas instead of whole states; the integration
  tests combine the two.

## API

```go
var ErrInvalidPosition, ErrNegativeCount, ErrForeignSnapshot, ErrEmptyHistory, ErrInvalidMaxSize error
func NewEditor() *Editor
func (e *Editor) Text() string
func (e *Editor) Cursor() int
func (e *Editor) Type(s string)
func (e *Editor) MoveTo(position int) error
func (e *Editor) Backspace(count int) error
func (e *Editor) Save() Snapshot
func (e *Editor) Restore(s Snapshot) error
func NewHistory[S any](maxSize int) (*History[S], error)  // Push, Pop, Size, IsEmpty
```

## Usage

```go
e := memento.NewEditor()
h, _ := memento.NewHistory[memento.Snapshot](20)
e.Type("Hello")
h.Push(e.Save())
e.Type(" World")
s, _ := h.Pop()
e.Restore(s) // e.Text() == "Hello"
```

## Common mistakes

* Exporting snapshot fields "for debugging", which lets every caller depend
  on them.
* Storing a slice that aliases the editor's buffer instead of a copy.
* Dropping the newest snapshot when the history is full.
* Reslicing `stack[1:]` forever, which keeps dropped items alive in the
  backing array.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./behavioral/memento/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
