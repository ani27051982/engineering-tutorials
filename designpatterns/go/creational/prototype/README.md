# Prototype (Go)

**What it is.** New objects are created by copying a configured example (the
prototype). A `Registry` stores named prototypes and hands out copies.

**When to use it.** When building an object from scratch is expensive or
verbose and most new objects start from the same template (documents, game
entities, default configurations).

## The real lesson: deep vs shallow copy

`d2 := *d` copies only the top-level struct. Slices, maps and pointers inside
are *shared*, so editing `d2.Sections[0]` edits the template too. `Clone()`
copies every level. The unit test `TestShallowCopyWouldShareState` shows the
bug; `TestMutatingCloneLeavesOriginalUntouched` proves `Clone` avoids it.

## Trade-offs

* Pro: cheap creation from a template; callers need not know how to build one.
* Con: every new field with reference semantics (slice, map, pointer) must be
  added to `Clone`, or the copy silently shares it. Cost of `Clone` is
  O(document size).

## API

```go
type Document struct { Title string; Tags []string; Metadata map[string]string; Sections []*Section }
func (d *Document) Clone() *Document          // deep copy; nil-safe
func (d *Document) AddSection(heading string, paragraphs ...string)
func NewRegistry() *Registry
func (r *Registry) Register(name string, proto *Document) // stores a private clone
func (r *Registry) Create(name string) (*Document, error) // ErrUnknownPrototype
func (r *Registry) Names() []string
```

## Usage

```go
reg := prototype.NewRegistry()
reg.Register("incident", template)
doc, _ := reg.Create("incident")
doc.Title = "DB outage" // template unchanged
```

## Common mistakes

* Copying the struct and calling it a clone (shallow copy).
* Copying a slice with `c.Tags = d.Tags` (shares the backing array).
* Registering the caller's pointer: the caller can then change the template.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./creational/prototype/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
