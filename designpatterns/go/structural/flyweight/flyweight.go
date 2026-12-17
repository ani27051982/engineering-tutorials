// Package flyweight shows the Flyweight pattern with a forest. The data that
// many trees share, a TreeType (name, color, texture), is the intrinsic state;
// it is created only through a TreeFactory cache, so each distinct
// combination exists once. A Tree keeps only its extrinsic state: x, y and a
// pointer to its TreeType. A Forest plants trees through the factory and
// reports how much memory the sharing saves.
//
// Behaviour matches fixtures/regression/flyweight.json.
//
// Author: Animesh Kumar Dubey
package flyweight

import (
	"errors"
	"fmt"
	"strings"
	"sync"
)

// Cost model used by Forest.MemoryEstimate.
const (
	// CoordinateBytes is the size of a tree's x and y (8 bytes each).
	CoordinateBytes = 16
	// ReferenceBytes is the size of one pointer to a shared TreeType.
	ReferenceBytes = 8
)

// ErrBlankField is returned for an empty or whitespace-only name, color or
// texture.
var ErrBlankField = errors.New("flyweight: blank tree-type field")

// TreeType is the flyweight: immutable intrinsic state shared by every tree
// of that kind. Its fields are unexported so no tree can recolour all oaks.
type TreeType struct {
	name, color, texture string
}

// Name returns the kind of tree, e.g. "Oak".
func (t *TreeType) Name() string { return t.name }

// Color returns the colour, e.g. "green".
func (t *TreeType) Color() string { return t.color }

// Texture returns the bark texture, e.g. "rough".
func (t *TreeType) Texture() string { return t.texture }

// Draw renders the type at a position supplied by the caller (extrinsic
// state): "Oak [green, rough] at (-3, 0)".
func (t *TreeType) Draw(x, y int) string {
	return fmt.Sprintf("%s [%s, %s] at (%d, %d)", t.name, t.color, t.texture, x, y)
}

// IntrinsicBytes is the size of the shared data in the cost model: the
// lengths of the three fields.
func (t *TreeType) IntrinsicBytes() int { return len(t.name) + len(t.color) + len(t.texture) }

// typeKey keeps the three fields apart. A concatenated string key would merge
// ("ab", "c", "d") and ("a", "bc", "d") into one type.
type typeKey struct{ name, color, texture string }

// TreeFactory creates each distinct TreeType once and returns the cached one
// afterwards. It is safe for concurrent use, since a factory is meant to be
// shared (for example by several forests).
type TreeFactory struct {
	mu    sync.Mutex
	types map[typeKey]*TreeType
	order []*TreeType // creation order; map iteration order is random
}

// NewTreeFactory returns an empty factory.
func NewTreeFactory() *TreeFactory {
	return &TreeFactory{types: make(map[typeKey]*TreeType)}
}

// GetTreeType returns the shared type for these fields, creating it on first
// use. Fields are validated before the cache is touched, so a rejected call
// (ErrBlankField) leaves nothing behind.
func (f *TreeFactory) GetTreeType(name, color, texture string) (*TreeType, error) {
	for _, field := range [][2]string{{"name", name}, {"color", color}, {"texture", texture}} {
		if strings.TrimSpace(field[1]) == "" {
			return nil, fmt.Errorf("%w: %s", ErrBlankField, field[0])
		}
	}
	key := typeKey{name, color, texture}
	f.mu.Lock()
	defer f.mu.Unlock()
	if t, ok := f.types[key]; ok {
		return t, nil
	}
	t := &TreeType{name, color, texture}
	f.types[key] = t
	f.order = append(f.order, t)
	return t, nil
}

// TypeCount returns how many distinct types the factory has created.
func (f *TreeFactory) TypeCount() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return len(f.order)
}

// Types returns the types in creation order (a copy).
func (f *TreeFactory) Types() []*TreeType {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]*TreeType(nil), f.order...)
}

// Tree is the context object: its own position plus a pointer to the shared
// type. It is a small value; copying it never copies the type's data.
type Tree struct {
	x, y int
	typ  *TreeType
}

// X returns the tree's x coordinate.
func (t Tree) X() int { return t.x }

// Y returns the tree's y coordinate.
func (t Tree) Y() int { return t.y }

// Type returns the shared TreeType.
func (t Tree) Type() *TreeType { return t.typ }

// Draw renders the shared type at this tree's position.
func (t Tree) Draw() string { return t.typ.Draw(t.x, t.y) }

// MemoryEstimate compares the cost model with and without sharing.
type MemoryEstimate struct {
	// WithFlyweight is trees x (coordinates + reference) + each type once.
	WithFlyweight int
	// WithoutFlyweight is trees x (coordinates + own copy of the type data).
	WithoutFlyweight int
	// Saved is WithoutFlyweight - WithFlyweight; negative with little sharing.
	Saved int
}

// Forest is the client: it plants trees whose types come from a factory.
// A Forest is not safe for concurrent use; its factory is.
type Forest struct {
	factory *TreeFactory
	trees   []Tree
}

// NewForest returns an empty forest using factory, or a new factory of its
// own when factory is nil. Pass one factory to several forests to share types
// between them.
func NewForest(factory *TreeFactory) *Forest {
	if factory == nil {
		factory = NewTreeFactory()
	}
	return &Forest{factory: factory}
}

// Factory returns the factory this forest uses.
func (f *Forest) Factory() *TreeFactory { return f.factory }

// PlantTree plants a tree at (x, y) of the given type, or returns
// ErrBlankField and plants nothing.
func (f *Forest) PlantTree(x, y int, name, color, texture string) (Tree, error) {
	t, err := f.factory.GetTreeType(name, color, texture)
	if err != nil {
		return Tree{}, err
	}
	tree := Tree{x: x, y: y, typ: t}
	f.trees = append(f.trees, tree)
	return tree, nil
}

// TreeCount returns the number of trees planted.
func (f *Forest) TreeCount() int { return len(f.trees) }

// TypeCount returns the number of types in the factory (every forest's, if
// the factory is shared).
func (f *Forest) TypeCount() int { return f.factory.TypeCount() }

// Draw returns one line per tree, in planting order.
func (f *Forest) Draw() []string {
	lines := make([]string, len(f.trees))
	for i, t := range f.trees {
		lines[i] = t.Draw()
	}
	return lines
}

// MemoryEstimate applies the cost model to this forest. Every type in the
// factory is counted once, including types only another forest uses.
func (f *Forest) MemoryEstimate() MemoryEstimate {
	shared := 0
	for _, t := range f.factory.Types() {
		shared += t.IntrinsicBytes()
	}
	with := len(f.trees)*(CoordinateBytes+ReferenceBytes) + shared
	without := 0
	for _, t := range f.trees {
		without += CoordinateBytes + t.typ.IntrinsicBytes()
	}
	return MemoryEstimate{WithFlyweight: with, WithoutFlyweight: without, Saved: without - with}
}
