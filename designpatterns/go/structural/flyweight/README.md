# Flyweight (Go)

**What it is.** Share the common, immutable part of many objects instead of
copying it into each one. A forest has many trees but few kinds: every oak
shares one `*TreeType` for `("Oak", "green", "rough")`, and each `Tree` keeps
only its `x`, `y` and that pointer.

## How it works

* *Intrinsic* state (the same for many objects) lives in the flyweight,
  `TreeType`. Its fields are unexported and it has only getters, so it cannot
  be changed after the factory created it.
* *Extrinsic* state (unique per object) stays in the context value, `Tree`,
  or is passed in: `(*TreeType).Draw(x, y)`.
* `(*TreeFactory).GetTreeType(name, color, texture)` returns the cached type
  for a known combination and creates one only for a new one. The map key is
  a struct of the three fields, so `("ab", "c", "d")` and `("a", "bc", "d")`
  stay different. The factory has a mutex because it is meant to be shared.
* `Forest` plants trees through the factory and reports the saving with
  `MemoryEstimate()`: with sharing each tree costs 16 bytes of coordinates
  plus an 8-byte pointer and each type is stored once; without sharing each
  tree carries its own copy of the type's data.

Five oaks: 5 × 24 + 13 = 133 bytes shared versus 5 × (16 + 13) = 145 bytes
copied. One oak alone costs *more* with the flyweight (37 vs 29): the pattern
pays off only through sharing.

## When to use it

* Very many objects, most of whose state repeats (map tiles, glyphs, particles,
  sprites, interned strings: Go 1.23's `unique` package is a flyweight cache).
* The repeated state can be made immutable and separated from the rest.

## Trade-offs

* Pro: memory drops from objects × shared data to kinds × shared data.
* Pro: comparing types is a pointer comparison.
* Con: code is split between intrinsic and extrinsic state.
* Con: the cache is long-lived shared state (hence the mutex); with few
  objects it costs more than it saves, and an unbounded cache never shrinks.

## API

```go
const CoordinateBytes, ReferenceBytes = 16, 8
func NewTreeFactory() *TreeFactory
func (f *TreeFactory) GetTreeType(name, color, texture string) (*TreeType, error) // ErrBlankField
func (f *TreeFactory) TypeCount() int
func (f *TreeFactory) Types() []*TreeType // creation order
func (t *TreeType) Name() / Color() / Texture() string
func (t *TreeType) Draw(x, y int) string  // "Oak [green, rough] at (-3, 0)"
func (t *TreeType) IntrinsicBytes() int
type Tree // X(), Y(), Type(), Draw()
func NewForest(factory *TreeFactory) *Forest // nil: a factory of its own
func (f *Forest) PlantTree(x, y int, name, color, texture string) (Tree, error)
func (f *Forest) TreeCount() / TypeCount() int
func (f *Forest) Draw() []string
func (f *Forest) MemoryEstimate() MemoryEstimate // WithFlyweight, WithoutFlyweight, Saved
```

## Usage

```go
forest := flyweight.NewForest(nil)
for x := range 1000 {
    forest.PlantTree(x, 0, "Oak", "green", "rough")
}
forest.TypeCount()              // 1
forest.Draw()[0]                // "Oak [green, rough] at (0, 0)"
forest.MemoryEstimate().Saved   // 4987
```

## Common mistakes

* Creating `&TreeType{...}` outside the factory: nothing is shared any more
  (here only an empty one is possible, since the fields are unexported).
* Exported, mutable fields on the flyweight: recolouring one oak recolours
  them all.
* A key built with `name + color + texture`, which merges different types; or
  validating after caching, which leaves bad types behind.
* Storing position inside the flyweight, which defeats the sharing.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./structural/flyweight/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
