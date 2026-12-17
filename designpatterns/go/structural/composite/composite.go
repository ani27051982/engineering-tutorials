// Package composite shows the Composite pattern with a small file system.
// A File (leaf) and a Directory (composite) share one Node interface, so code
// that asks for a size, a file count, a search or a listing never needs to
// know whether it holds one file or a whole tree.
//
// Behaviour matches fixtures/regression/composite.json.
//
// Author: Animesh Kumar Dubey
package composite

import (
	"errors"
	"fmt"
	"sort"
	"strings"
)

// Errors returned by NewFile, NewDirectory and Add. Callers test them with
// errors.Is; each is wrapped with the offending name.
var (
	// ErrInvalidName: a name that is blank or contains "/".
	ErrInvalidName = errors.New("composite: invalid node name")
	// ErrNegativeSize: a file size below zero.
	ErrNegativeSize = errors.New("composite: negative file size")
	// ErrNotADirectory: Add on a file.
	ErrNotADirectory = errors.New("composite: not a directory")
	// ErrCycle: adding a directory to itself or to one of its descendants.
	ErrCycle = errors.New("composite: a directory cannot contain itself")
	// ErrHasParent: adding a node that is already inside a directory.
	ErrHasParent = errors.New("composite: node already has a parent")
	// ErrDuplicateName: adding a child whose name the directory already uses.
	ErrDuplicateName = errors.New("composite: duplicate name in directory")
)

// Node is the component interface shared by files and directories. It is
// sealed (the unexported methods can only be implemented in this package)
// because Directory.Add relies on every node keeping the tree invariants.
type Node interface {
	// Name returns the node's own name (not a path).
	Name() string
	// IsDirectory reports whether the node is a Directory.
	IsDirectory() bool
	// Size returns bytes: a file's own size, a directory's total.
	Size() int64
	// FileCount returns 1 for a file, the number of files below a directory.
	FileCount() int
	// FindByExtension returns the paths of the files whose extension is ext,
	// in listing order. Paths start with this node's name.
	FindByExtension(ext string) []string
	// Listing returns one indented line per node, in pre-order.
	Listing() []string
	// Add attaches child. A File always returns ErrNotADirectory.
	Add(child Node) error
	// HasParent reports whether the node is already inside a directory.
	HasParent() bool
	// Contains reports whether n is this node or somewhere below it
	// (identity, not equal names).
	Contains(n Node) bool

	collect(ext, prefix string, out []string) []string
	lines(depth int, out []string) []string
	attach()
}

// checkName rejects names that would make paths ambiguous or invisible.
func checkName(name string) error {
	if strings.TrimSpace(name) == "" || strings.Contains(name, "/") {
		return fmt.Errorf("%w: %q", ErrInvalidName, name)
	}
	return nil
}

// extension is the text after the last dot. A name without a dot, or whose
// only dot is its first character (".txt"), has none.
func extension(name string) (string, bool) {
	dot := strings.LastIndexByte(name, '.')
	if dot <= 0 {
		return "", false
	}
	return name[dot+1:], true
}

// File is the leaf.
type File struct {
	name     string
	size     int64
	attached bool
}

// NewFile returns a file of sizeBytes bytes, or ErrInvalidName /
// ErrNegativeSize.
func NewFile(name string, sizeBytes int64) (*File, error) {
	if err := checkName(name); err != nil {
		return nil, err
	}
	if sizeBytes < 0 {
		return nil, fmt.Errorf("%w: %s has %d bytes", ErrNegativeSize, name, sizeBytes)
	}
	return &File{name: name, size: sizeBytes}, nil
}

// Name returns the file name.
func (f *File) Name() string { return f.name }

// IsDirectory returns false.
func (f *File) IsDirectory() bool { return false }

// Size returns the file's own size.
func (f *File) Size() int64 { return f.size }

// FileCount returns 1.
func (f *File) FileCount() int { return 1 }

// FindByExtension returns [name] when the extension matches, else an empty list.
func (f *File) FindByExtension(ext string) []string { return f.collect(ext, "", []string{}) }

// Listing returns the single line "<name> (<size> B)".
func (f *File) Listing() []string { return f.lines(0, nil) }

// Add always fails: a file cannot have children. Keeping Add on Node (the
// "transparent" composite) spares callers a type switch.
func (f *File) Add(child Node) error {
	return fmt.Errorf("%w: %s", ErrNotADirectory, f.name)
}

// HasParent reports whether the file is inside a directory.
func (f *File) HasParent() bool { return f.attached }

// Contains is true only for the file itself.
func (f *File) Contains(n Node) bool { return n == Node(f) }

func (f *File) collect(ext, prefix string, out []string) []string {
	if e, ok := extension(f.name); ok && e == ext {
		out = append(out, prefix+f.name)
	}
	return out
}

func (f *File) lines(depth int, out []string) []string {
	return append(out, fmt.Sprintf("%s%s (%d B)", strings.Repeat("  ", depth), f.name, f.size))
}

func (f *File) attach() { f.attached = true }

// Directory is the composite: it answers every question by asking its
// children.
type Directory struct {
	name     string
	children []Node
	attached bool
}

// NewDirectory returns an empty directory, or ErrInvalidName.
func NewDirectory(name string) (*Directory, error) {
	if err := checkName(name); err != nil {
		return nil, err
	}
	return &Directory{name: name}, nil
}

// Name returns the directory name.
func (d *Directory) Name() string { return d.name }

// IsDirectory returns true.
func (d *Directory) IsDirectory() bool { return true }

// Children returns a sorted copy of the children, so callers cannot bypass
// Add and its checks by appending to the internal slice.
func (d *Directory) Children() []Node {
	out := append([]Node(nil), d.children...)
	// Byte order of UTF-8 equals code point order: "Build" < "README" <
	// "app.bin" on every machine, unlike a locale-aware collation.
	sort.Slice(out, func(i, j int) bool { return out[i].Name() < out[j].Name() })
	return out
}

// Size returns the sum of the children's sizes (0 when empty).
func (d *Directory) Size() int64 {
	var total int64
	for _, c := range d.children {
		total += c.Size()
	}
	return total
}

// FileCount returns the number of files below the directory; directories
// themselves are not counted.
func (d *Directory) FileCount() int {
	n := 0
	for _, c := range d.children {
		n += c.FileCount()
	}
	return n
}

// FindByExtension returns matching file paths, e.g. "home/notes/todo.txt".
func (d *Directory) FindByExtension(ext string) []string {
	return d.collect(ext, "", []string{})
}

// Listing returns the tree, e.g. ["src/ (150 B)", "  main.go (120 B)"].
func (d *Directory) Listing() []string { return d.lines(0, nil) }

// Add attaches child. The checks run in this order and a failure changes
// nothing: ErrCycle, ErrHasParent, ErrDuplicateName.
func (d *Directory) Add(child Node) error {
	// Checking only child == d is not enough: adding an ancestor would also
	// close a cycle and make Size recurse forever.
	if child.Contains(d) {
		return fmt.Errorf("%w: %s into %s", ErrCycle, child.Name(), d.name)
	}
	if child.HasParent() {
		return fmt.Errorf("%w: %s", ErrHasParent, child.Name())
	}
	for _, c := range d.children {
		if c.Name() == child.Name() {
			return fmt.Errorf("%w: %s/%s", ErrDuplicateName, d.name, child.Name())
		}
	}
	d.children = append(d.children, child)
	child.attach()
	return nil
}

// HasParent reports whether the directory is inside another directory.
func (d *Directory) HasParent() bool { return d.attached }

// Contains reports whether n is d or below d.
func (d *Directory) Contains(n Node) bool {
	if n == Node(d) {
		return true
	}
	for _, c := range d.children {
		if c.Contains(n) {
			return true
		}
	}
	return false
}

func (d *Directory) collect(ext, prefix string, out []string) []string {
	here := prefix + d.name + "/"
	for _, c := range d.Children() {
		out = c.collect(ext, here, out)
	}
	return out
}

func (d *Directory) lines(depth int, out []string) []string {
	out = append(out, fmt.Sprintf("%s%s/ (%d B)", strings.Repeat("  ", depth), d.name, d.Size()))
	for _, c := range d.Children() {
		out = c.lines(depth+1, out)
	}
	return out
}

func (d *Directory) attach() { d.attached = true }
