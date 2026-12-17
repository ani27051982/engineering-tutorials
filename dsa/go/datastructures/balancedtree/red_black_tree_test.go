// Unit tests for red_black_tree.go in the balancedtree package.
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

func TestRedBlackEmpty(t *testing.T) {
	tree := NewRedBlack()
	if _, err := tree.Min(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Min: %v", err)
	}
	if _, err := tree.Max(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Max: %v", err)
	}
	if tree.Remove(1) || tree.Contains(1) || tree.Height() != 0 || tree.BlackHeight() != 0 || !tree.Validate() {
		t.Error("empty tree state")
	}
	if tree.InOrder() == nil || tree.PreOrderColors() == nil {
		t.Error("traversals must be non-nil")
	}
}

func TestRedBlackInsertCases(t *testing.T) {
	tree := NewRedBlack()
	tree.Insert(1)
	if got := tree.PreOrderColors(); !slices.Equal(got, []ColoredValue{{1, Black}}) {
		t.Fatalf("single node: %v", got)
	}
	tree.Insert(2)
	tree.Insert(3) // case 3 (right): rotate left at 1
	if got := tree.PreOrderColors(); !slices.Equal(got, []ColoredValue{{2, Black}, {1, Red}, {3, Red}}) {
		t.Fatalf("after 1,2,3: %v", got)
	}
	tree.Insert(4) // case 1: recolour, root stays black
	if got := tree.PreOrderColors(); !slices.Equal(got, []ColoredValue{{2, Black}, {1, Black}, {3, Black}, {4, Red}}) {
		t.Fatalf("after 4: %v", got)
	}
	if tree.Insert(3) || tree.Size() != 4 || !tree.Validate() || tree.BlackHeight() != 2 {
		t.Fatal("duplicate insert or invariants")
	}
}

func TestColorString(t *testing.T) {
	if Red.String() != "R" || Black.String() != "B" {
		t.Fatal("Color.String")
	}
}

// TestRedBlackRandomAgainstSet runs seeded random inserts and removes,
// checking Validate, the height bound and the contents after every step.
func TestRedBlackRandomAgainstSet(t *testing.T) {
	rng := rand.New(rand.NewSource(8))
	tree := NewRedBlack()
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
		if bound := 2 * math.Log2(float64(tree.Size())+1); float64(tree.Height()) > bound {
			t.Fatalf("height %d exceeds 2*log2(n+1) = %.2f", tree.Height(), bound)
		}
	}
	for x := range set {
		if !tree.Contains(x) {
			t.Fatalf("lost %d", x)
		}
	}
}

func TestRedBlackRemoveEverything(t *testing.T) {
	tree := NewRedBlack()
	for v := 0; v < 64; v++ {
		tree.Insert(v)
	}
	for v := 0; v < 64; v += 2 {
		tree.Remove(v)
	}
	for v := 63; v >= 0; v -= 2 {
		if !tree.Remove(v) || !tree.Validate() {
			t.Fatalf("Remove(%d)", v)
		}
	}
	if tree.Size() != 0 || tree.root != tree.sentinel {
		t.Fatal("tree not empty")
	}
}

func TestRedBlackValidateDetectsCorruption(t *testing.T) {
	tree := NewRedBlack()
	for v := 1; v <= 5; v++ {
		tree.Insert(v)
	}
	tree.root.color = Red
	if tree.Validate() {
		t.Fatal("Validate missed a red root")
	}
	tree.root.color = Black
	tree.root.left.color = Red // unequal black heights
	if tree.Validate() {
		t.Fatal("Validate missed unequal black heights")
	}
}
