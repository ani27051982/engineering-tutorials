// Unit tests for binary_tree.go in the binarytree package.
//
// Author: Animesh Kumar Dubey

package binarytree

import (
	"errors"
	"math/rand"
	"reflect"
	"slices"
	"testing"
)

const null = -1 << 62 // marks a null entry in lo()

// lo builds a level-order list from ints, null meaning "no node".
func lo(values ...int) []*int {
	out := make([]*int, len(values))
	for i, v := range values {
		if v != null {
			out[i] = Val(v)
		}
	}
	return out
}

// unptr turns a level-order list back into ints for comparison.
func unptr(values []*int) []int {
	out := make([]int, len(values))
	for i, v := range values {
		out[i] = null
		if v != nil {
			out[i] = *v
		}
	}
	return out
}

func mustTree(t *testing.T, values ...int) *Tree {
	t.Helper()
	tree, err := FromLevelOrder(lo(values...))
	if err != nil {
		t.Fatal(err)
	}
	return tree
}

func TestFromLevelOrderInvalid(t *testing.T) {
	for _, values := range [][]int{{null, 1}, {1, null, null, 5}, {1, null, 2, null, null, 3}} {
		if _, err := FromLevelOrder(lo(values...)); !errors.Is(err, ErrInvalidLevelOrder) {
			t.Errorf("FromLevelOrder(%v): %v", values, err)
		}
	}
}

func TestFromLevelOrderEmptyForms(t *testing.T) {
	for _, values := range [][]*int{nil, {}, {nil}, {nil, nil}} {
		tree, err := FromLevelOrder(values)
		if err != nil || tree.Size() != 0 || tree.Height() != 0 || len(tree.ToLevelOrder()) != 0 {
			t.Errorf("FromLevelOrder(%v): %v", values, err)
		}
	}
}

func TestLevelOrderRoundTrip(t *testing.T) {
	cases := []struct{ in, want []int }{
		{[]int{1, null, null, null}, []int{1}},
		{[]int{1, 2, 3, null, null, null, null}, []int{1, 2, 3}},
		{[]int{1, null, 2, null, 3}, []int{1, null, 2, null, 3}},
		{[]int{5, 4, 8, 11, null, 13, 4, 7, 2, null, null, null, 1}, []int{5, 4, 8, 11, null, 13, 4, 7, 2, null, null, null, 1}},
	}
	for _, c := range cases {
		if got := unptr(mustTree(t, c.in...).ToLevelOrder()); !slices.Equal(got, c.want) {
			t.Errorf("round trip of %v = %v, want %v", c.in, got, c.want)
		}
	}
}

func TestTraversals(t *testing.T) {
	//        1
	//      2   3
	//     4 5    6
	tree := mustTree(t, 1, 2, 3, 4, 5, null, 6)
	want := map[string][]int{
		"pre": {1, 2, 4, 5, 3, 6}, "in": {4, 2, 5, 1, 3, 6}, "post": {4, 5, 2, 6, 3, 1},
	}
	got := map[string][][]int{
		"pre":  {tree.PreOrder(), tree.PreOrderIterative()},
		"in":   {tree.InOrder(), tree.InOrderIterative()},
		"post": {tree.PostOrder(), tree.PostOrderIterative()},
	}
	for name, pair := range got {
		for _, g := range pair {
			if !slices.Equal(g, want[name]) {
				t.Errorf("%s-order = %v, want %v", name, g, want[name])
			}
		}
	}
	if lv := tree.LevelOrder(); !reflect.DeepEqual(lv, [][]int{{1}, {2, 3}, {4, 5, 6}}) {
		t.Errorf("LevelOrder = %v", lv)
	}
	if tree.Size() != 6 || tree.Height() != 3 {
		t.Errorf("Size %d Height %d", tree.Size(), tree.Height())
	}
}

func TestEmptyTreeTraversalsAreNonNil(t *testing.T) {
	var tree Tree
	for name, got := range map[string][]int{
		"pre": tree.PreOrder(), "in": tree.InOrder(), "post": tree.PostOrder(),
		"preIt": tree.PreOrderIterative(), "inIt": tree.InOrderIterative(), "postIt": tree.PostOrderIterative(),
	} {
		if got == nil || len(got) != 0 {
			t.Errorf("%s = %#v", name, got)
		}
	}
	if lv := tree.LevelOrder(); lv == nil || len(lv) != 0 {
		t.Errorf("LevelOrder = %#v", lv)
	}
	if _, err := tree.LCA(1, 1); !errors.Is(err, ErrValueNotFound) {
		t.Errorf("LCA on empty: %v", err)
	}
	tree.Mirror() // no panic
}

func TestMirror(t *testing.T) {
	tree := mustTree(t, 1, 2, 3, 4, null, null, 5)
	tree.Mirror()
	if got := unptr(tree.ToLevelOrder()); !slices.Equal(got, []int{1, 3, 2, 5, null, null, 4}) {
		t.Fatalf("mirrored level order = %v", got)
	}
	if got := tree.InOrder(); !slices.Equal(got, []int{5, 3, 1, 2, 4}) {
		t.Fatalf("mirrored in-order = %v", got)
	}
}

func TestLCA(t *testing.T) {
	tree := mustTree(t, 3, 5, 1, 6, 2, 0, 8, null, null, 7, 4)
	cases := []struct{ a, b, want int }{
		{5, 1, 3}, {5, 4, 5}, {7, 4, 2}, {6, 4, 5}, {0, 8, 1}, {7, 7, 7}, {3, 8, 3},
	}
	for _, c := range cases {
		if got, err := tree.LCA(c.a, c.b); got != c.want || err != nil {
			t.Errorf("LCA(%d, %d) = %d, %v; want %d", c.a, c.b, got, err, c.want)
		}
	}
	if _, err := tree.LCA(5, 99); !errors.Is(err, ErrValueNotFound) {
		t.Errorf("LCA(5, 99): %v", err)
	}
}

func TestLCADuplicateValuesUseFirstPreorderOccurrence(t *testing.T) {
	//      1
	//    2   2
	//   3      4
	tree := mustTree(t, 1, 2, 2, 3, null, null, 4)
	if got, _ := tree.LCA(2, 3); got != 2 { // the first 2 (left) is an ancestor of 3
		t.Fatalf("LCA(2, 3) = %d, want 2", got)
	}
	if got, _ := tree.LCA(2, 4); got != 1 { // 4 is under the SECOND 2
		t.Fatalf("LCA(2, 4) = %d, want 1", got)
	}
}

// TestIterativeTraversalsMatchRecursiveOnRandomTrees builds random shapes.
func TestIterativeTraversalsMatchRecursiveOnRandomTrees(t *testing.T) {
	rng := rand.New(rand.NewSource(4))
	for round := 0; round < 200; round++ {
		n := rng.Intn(30)
		values := make([]int, n)
		for i := range values {
			values[i] = i
			if i > 0 && rng.Intn(4) == 0 {
				values[i] = null
			}
		}
		tree, err := FromLevelOrder(lo(values...))
		if err != nil {
			continue // a random list may leave a value without a parent
		}
		if !slices.Equal(tree.PreOrder(), tree.PreOrderIterative()) ||
			!slices.Equal(tree.InOrder(), tree.InOrderIterative()) ||
			!slices.Equal(tree.PostOrder(), tree.PostOrderIterative()) {
			t.Fatalf("iterative and recursive traversals differ for %v", values)
		}
		again, err := FromLevelOrder(tree.ToLevelOrder())
		if err != nil || !slices.Equal(unptr(again.ToLevelOrder()), unptr(tree.ToLevelOrder())) {
			t.Fatalf("ToLevelOrder does not round-trip for %v", values)
		}
	}
}
