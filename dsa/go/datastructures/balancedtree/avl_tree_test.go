// Unit tests for avl_tree.go in the balancedtree package.
//
// Author: Animesh Kumar Dubey

package balancedtree

import (
	"errors"
	"math"
	"math/rand"
	"slices"
	"testing"
)

// avlHeightBound is the AVL worst case: h < 1.4405*log2(n+2) - 0.3277.
func avlHeightBound(n int) float64 { return 1.4405*math.Log2(float64(n)+2) - 0.3277 }

func TestAVLEmpty(t *testing.T) {
	var tree AVLTree // zero value is usable
	if _, err := tree.Min(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Min: %v", err)
	}
	if _, err := tree.Max(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Max: %v", err)
	}
	if tree.Remove(1) || tree.Contains(1) || tree.Height() != 0 || !tree.Validate() {
		t.Error("empty tree state")
	}
	if tree.InOrder() == nil || tree.PreOrder() == nil {
		t.Error("traversals must be non-nil")
	}
}

// TestAVLRotations covers the four insert cases with their textbook shapes.
func TestAVLRotations(t *testing.T) {
	cases := map[string]struct{ insert, pre []int }{
		"LL": {[]int{3, 2, 1}, []int{2, 1, 3}},
		"RR": {[]int{1, 2, 3}, []int{2, 1, 3}},
		"LR": {[]int{3, 1, 2}, []int{2, 1, 3}},
		"RL": {[]int{1, 3, 2}, []int{2, 1, 3}},
	}
	for name, c := range cases {
		tree := NewAVL()
		for _, v := range c.insert {
			tree.Insert(v)
		}
		if got := tree.PreOrder(); !slices.Equal(got, c.pre) || !tree.Validate() {
			t.Errorf("%s: PreOrder = %v, want %v", name, got, c.pre)
		}
	}
}

func TestAVLDuplicatesAndRemove(t *testing.T) {
	tree := NewAVL()
	for _, v := range []int{50, 30, 70, 20, 40, 60, 80} {
		tree.Insert(v)
	}
	if tree.Insert(40) || tree.Size() != 7 {
		t.Fatal("duplicate insert changed the tree")
	}
	if !tree.Remove(50) || tree.Remove(50) || !tree.Validate() {
		t.Fatal("Remove(50) of the root")
	}
	if got := tree.PreOrder(); got[0] != 60 { // the successor took the root's place
		t.Fatalf("PreOrder = %v", got)
	}
	minV, _ := tree.Min()
	maxV, _ := tree.Max()
	if minV != 20 || maxV != 80 || !slices.Equal(tree.InOrder(), []int{20, 30, 40, 60, 70, 80}) {
		t.Fatalf("Min %d Max %d InOrder %v", minV, maxV, tree.InOrder())
	}
}

// TestAVLRandomAgainstSet runs seeded random inserts and removes, checking
// Validate, the height bound and the contents after every step.
func TestAVLRandomAgainstSet(t *testing.T) {
	rng := rand.New(rand.NewSource(1))
	tree := NewAVL()
	set := map[int]bool{}
	for step := 0; step < 4000; step++ {
		x := rng.Intn(300)
		if rng.Intn(3) > 0 {
			if tree.Insert(x) == set[x] {
				t.Fatalf("Insert(%d) disagrees with the set", x)
			}
			set[x] = true
		} else {
			if tree.Remove(x) != set[x] {
				t.Fatalf("Remove(%d) disagrees with the set", x)
			}
			delete(set, x)
		}
		if !tree.Validate() {
			t.Fatalf("step %d: invalid tree", step)
		}
		if tree.Size() > 0 && float64(tree.Height()) >= avlHeightBound(tree.Size()) {
			t.Fatalf("height %d exceeds the AVL bound for n=%d", tree.Height(), tree.Size())
		}
	}
	if len(tree.InOrder()) != len(set) {
		t.Fatalf("InOrder has %d values, set %d", len(tree.InOrder()), len(set))
	}
}

func TestAVLValidateDetectsCorruption(t *testing.T) {
	tree := NewAVL()
	for v := 1; v <= 7; v++ {
		tree.Insert(v)
	}
	tree.root.left.height = 5 // a wrong stored height
	if tree.Validate() {
		t.Fatal("Validate missed a wrong height")
	}
	tree.root.left.height = 2
	tree.root.left.value = 100 // breaks BST order
	if tree.Validate() {
		t.Fatal("Validate missed broken order")
	}
}
