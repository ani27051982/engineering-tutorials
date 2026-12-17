# Composite (Go)

**What it is.** Treat single objects and trees of objects through the same
interface. A `*File` (leaf) and a `*Directory` (composite) are both a `Node`:
ask either for its `Size()`, `FileCount()`, `FindByExtension(ext)` or
`Listing()`, and a directory answers by asking its children.

## How it works

* `Node` is the component interface. It is *sealed* (it has unexported
  methods), because `Directory.Add` relies on every node keeping the tree
  rules; outside packages use the two node types this package provides.
* This is the *transparent* variant: `Add` is on `Node`, so callers need no
  type switch, and `(*File).Add` returns `ErrNotADirectory`.
* `(*Directory).Add` keeps the structure a tree, and a failed add changes
  nothing. Checks, in order: `ErrCycle` (the child is the directory or one of
  its ancestors, found with `child.Contains(d)`), `ErrHasParent`,
  `ErrDuplicateName`.
* Children are visited in byte order of their names, which for UTF-8 is code
  point order: `Build` < `README` < `app.bin`, the same in every language.

```text
project/ (2205 B)
  Build/ (2048 B)
    app.bin (2048 B)
  README (7 B)
  src/ (150 B)
    main.go (120 B)
    util.go (30 B)
```

## When to use it

* The data is a part-whole hierarchy: file systems, UI trees, menus,
  organisation charts, expression trees, bills of materials.
* Clients should not care whether they hold one item or a group.

## Trade-offs

* Pro: client code is uniform; recursive operations are one method each.
* Pro: new node kinds slot in (inside this package).
* Con: the interface is as wide as the widest node (`Add` on a file only fails).
* Con: rules such as "no cycles" must be enforced by hand.

## API

```go
type Node interface {
    Name() string; IsDirectory() bool
    Size() int64; FileCount() int
    FindByExtension(ext string) []string // "home/notes/todo.txt"
    Listing() []string
    Add(child Node) error
    HasParent() bool; Contains(n Node) bool // identity
}
func NewFile(name string, sizeBytes int64) (*File, error) // ErrInvalidName, ErrNegativeSize
func NewDirectory(name string) (*Directory, error)        // ErrInvalidName
func (d *Directory) Children() []Node                     // sorted copy
```

A name must be non-blank and without `/`. The extension is the text after the
last dot; `.txt` and `Makefile` have none, and the match is case-sensitive.

## Usage

```go
root, _ := composite.NewDirectory("root")
docs, _ := composite.NewDirectory("docs")
a, _ := composite.NewFile("a.txt", 40)
c, _ := composite.NewFile("c.txt", 5)
_ = docs.Add(a)
_ = root.Add(docs)
_ = root.Add(c)
root.Size()                 // 45
root.FindByExtension("txt") // [root/c.txt root/docs/a.txt]
```

## Common mistakes

* Checking only `child == d`: adding an ancestor still closes a cycle and
  `Size()` recurses until the stack overflows.
* Matching with `strings.Contains(name, ".txt")`, which finds `notes.txt.bak`.
* Returning the internal children slice: callers can append to it and bypass
  `Add`'s checks.
* Ranging over a map of children: Go randomises map order, so listings change
  from run to run.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./structural/composite/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
