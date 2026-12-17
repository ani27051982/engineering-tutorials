//go:build regression

// Regression tests: composite.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/structural/composite"
)

func TestFixtureComposite(t *testing.T) {
	var fx struct {
		Cases []gof1ScriptCase `json:"cases"`
	}
	loadFixture(t, "composite", &fx)
	for _, c := range fx.Cases {
		nodes := map[string]composite.Node{}
		for i, op := range c.Ops {
			checkResult(t, c, i, applyNodeOp(nodes, op))
		}
	}
}

// applyNodeOp runs one op against the case's table name -> node. A later
// dir/file op with the same name replaces the table entry only.
func applyNodeOp(nodes map[string]composite.Node, op []any) any {
	switch gof1Str(op, 0) {
	case "dir":
		d, err := composite.NewDirectory(gof1Str(op, 1))
		if err != nil {
			return errorMarker
		}
		nodes[gof1Str(op, 1)] = d
		return nil
	case "file":
		f, err := composite.NewFile(gof1Str(op, 1), int64(gof1Num(op, 2)))
		if err != nil {
			return errorMarker
		}
		nodes[gof1Str(op, 1)] = f
		return nil
	case "add":
		if err := nodes[gof1Str(op, 1)].Add(nodes[gof1Str(op, 2)]); err != nil {
			return errorMarker
		}
		return nil
	}
	n := nodes[gof1Str(op, 1)]
	switch gof1Str(op, 0) {
	case "size":
		return n.Size()
	case "file_count":
		return n.FileCount()
	case "find":
		return n.FindByExtension(gof1Str(op, 2))
	case "listing":
		return n.Listing()
	}
	panic("unknown op " + gof1Str(op, 0))
}

// Bug: Add checked only child == d, so adding an ancestor (c.Add(a) with
// a/b/c) closed a cycle and Size() recursed until the stack overflowed.
func TestRegressionCompositeAddingAnAncestorIsACycle(t *testing.T) {
	a, _ := composite.NewDirectory("a")
	b, _ := composite.NewDirectory("b")
	c, _ := composite.NewDirectory("c")
	_ = a.Add(b)
	_ = b.Add(c)
	// a already has no parent, so only the cycle check can stop this.
	if err := c.Add(a); !errors.Is(err, composite.ErrCycle) {
		t.Fatalf("c.Add(a) = %v", err)
	}
	if a.Size() != 0 || c.FileCount() != 0 {
		t.Fatal("tree changed")
	}
}

// Bug: matching extensions with strings.Contains(name, ".txt") also found
// notes.txt.bak and the extension-less dotfile ".txt".
func TestRegressionCompositeExtensionIsTextAfterTheLastDot(t *testing.T) {
	d, _ := composite.NewDirectory("d")
	for _, name := range []string{"notes.txt.bak", ".txt", "a.txt"} {
		f, _ := composite.NewFile(name, 1)
		_ = d.Add(f)
	}
	if got := d.FindByExtension("txt"); !reflect.DeepEqual(got, []string{"d/a.txt"}) {
		t.Fatalf("got %q", got)
	}
}

// Bug: iterating children in insertion order (or a case-insensitive sort)
// made listings differ between runs and languages.
func TestRegressionCompositeListingUsesOrdinalNameOrder(t *testing.T) {
	d, _ := composite.NewDirectory("p")
	for _, name := range []string{"src", "app.bin", "README", "Build"} {
		f, _ := composite.NewFile(name, 0)
		_ = d.Add(f)
	}
	want := []string{"p/ (0 B)", "  Build (0 B)", "  README (0 B)", "  app.bin (0 B)", "  src (0 B)"}
	if got := d.Listing(); !reflect.DeepEqual(got, want) {
		t.Fatalf("got %q", got)
	}
}
