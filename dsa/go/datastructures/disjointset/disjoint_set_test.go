// Unit tests for disjoint_set.go in the disjointset package.
//
// Author: Animesh Kumar Dubey

package disjointset

import (
	"errors"
	"math/rand"
	"reflect"
	"testing"
)

// checkDSUInvariants verifies set sizes, the count of roots and that ranks
// bound tree heights.
func checkDSUInvariants(t *testing.T, d *DisjointSet) {
	t.Helper()
	roots, total := 0, 0
	for x := range d.parent {
		if d.parent[x] == x {
			roots++
			total += d.setSize[x]
		}
		depth, y := 0, x
		for d.parent[y] != y {
			y = d.parent[y]
			depth++
		}
		if depth > d.rank[y] {
			t.Fatalf("element %d at depth %d under a root of rank %d", x, depth, d.rank[y])
		}
	}
	if roots != d.sets || total != len(d.parent) {
		t.Fatalf("%d roots (count %d), sizes add up to %d of %d", roots, d.sets, total, len(d.parent))
	}
}

func TestNewErrors(t *testing.T) {
	if _, err := New(-1); !errors.Is(err, ErrNegativeSize) {
		t.Fatalf("New(-1): %v", err)
	}
	d, err := New(0)
	if err != nil || d.Count() != 0 || d.Groups() == nil || len(d.Groups()) != 0 {
		t.Fatalf("New(0): %v", err)
	}
}

func TestOutOfRange(t *testing.T) {
	d, _ := New(3)
	if _, err := d.Find(3); !errors.Is(err, ErrElementOutOfRange) {
		t.Errorf("Find(3): %v", err)
	}
	if _, err := d.Union(0, -1); !errors.Is(err, ErrElementOutOfRange) {
		t.Errorf("Union(0, -1): %v", err)
	}
	if _, err := d.Connected(5, 0); !errors.Is(err, ErrElementOutOfRange) {
		t.Errorf("Connected(5, 0): %v", err)
	}
	if _, err := d.SizeOf(-1); !errors.Is(err, ErrElementOutOfRange) {
		t.Errorf("SizeOf(-1): %v", err)
	}
	if d.Count() != 3 {
		t.Error("a failed union merged sets")
	}
}

func TestUnionByRankRule(t *testing.T) {
	d, _ := New(6)
	d.Union(1, 0) // tie: 1 wins, rank[1] = 1
	d.Union(2, 1) // rank 0 < 1: 2 goes under 1
	if r, _ := d.Find(2); r != 1 || d.rank[1] != 1 {
		t.Fatalf("Find(2) = %d rank[1] = %d", r, d.rank[1])
	}
	d.Union(3, 4)
	d.Union(4, 1) // tie of ranks: 4's root (3) wins
	if r, _ := d.Find(0); r != 3 || d.rank[3] != 2 {
		t.Fatalf("Find(0) = %d rank[3] = %d", r, d.rank[3])
	}
	checkDSUInvariants(t, d)
	if size, _ := d.SizeOf(2); size != 5 || d.Count() != 2 {
		t.Fatalf("SizeOf(2) = %d Count = %d", size, d.Count())
	}
	if got := d.Groups(); !reflect.DeepEqual(got, [][]int{{0, 1, 2, 3, 4}, {5}}) {
		t.Fatalf("Groups = %v", got)
	}
}

func TestPathCompressionFlattens(t *testing.T) {
	d, _ := New(8)
	d.Union(0, 1)
	d.Union(2, 3)
	d.Union(0, 2)
	d.Union(4, 5)
	d.Union(6, 7)
	d.Union(4, 6)
	d.Union(0, 4) // a tree of height 3 rooted at 0
	d.Find(7)
	for _, x := range []int{7, 6, 4} {
		if d.parent[x] != 0 {
			t.Fatalf("after Find(7), parent[%d] = %d, want the root 0", x, d.parent[x])
		}
	}
	checkDSUInvariants(t, d)
}

// TestDSURandomAgainstLabels compares against a naive "label per element"
// model with seeded random unions.
func TestDSURandomAgainstLabels(t *testing.T) {
	rng := rand.New(rand.NewSource(10))
	const n = 50
	d, _ := New(n)
	label := make([]int, n)
	for i := range label {
		label[i] = i
	}
	for step := 0; step < 300; step++ {
		a, b := rng.Intn(n), rng.Intn(n)
		merged, _ := d.Union(a, b)
		if merged != (label[a] != label[b]) {
			t.Fatalf("Union(%d, %d) = %v", a, b, merged)
		}
		old := label[b]
		for i := range label {
			if label[i] == old {
				label[i] = label[a]
			}
		}
		x, y := rng.Intn(n), rng.Intn(n)
		if c, _ := d.Connected(x, y); c != (label[x] == label[y]) {
			t.Fatalf("Connected(%d, %d) = %v", x, y, c)
		}
		checkDSUInvariants(t, d)
	}
}
