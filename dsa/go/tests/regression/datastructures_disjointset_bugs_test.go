//go:build regression

// Regression tests: datastructures disjointset bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/disjointset"
)

// Named bug regressions for union-find.

// DSFind is Find for elements known to be in range.
func DSFind(t *testing.T, d *disjointset.DisjointSet, x int) int {
	t.Helper()
	r, err := d.Find(x)
	if err != nil {
		t.Fatal(err)
	}
	return r
}

// Bug (union_by_rank_tie_makes_first_root_parent): on equal ranks the
// SECOND argument's root was kept, so Find reported a different
// representative than every other language.
func TestDSUnionByRankTieMakesFirstRootParent(t *testing.T) {
	d, _ := disjointset.New(4)
	d.Union(3, 1)
	if DSFind(t, d, 1) != 3 {
		t.Fatalf("after Union(3, 1), Find(1) = %d, want 3", DSFind(t, d, 1))
	}
	d.Union(0, 2)
	d.Union(0, 3) // tie again (both rank 1): 0's root wins
	for x := 0; x < 4; x++ {
		if DSFind(t, d, x) != 0 {
			t.Fatalf("Find(%d) = %d, want 0", x, DSFind(t, d, x))
		}
	}
}

// Bug (union_by_rank_increments_rank_only_on_tie): incrementing the rank on
// every union makes a later tie look like a win for the wrong root.
func TestDSUnionByRankIncrementsRankOnlyOnTie(t *testing.T) {
	d, _ := disjointset.New(5)
	d.Union(0, 1) // tie: rank[0] = 1
	d.Union(0, 2) // 0 is taller: rank[0] must STAY 1
	d.Union(3, 4) // tie: rank[3] = 1
	d.Union(3, 0) // tie of ranks 1 and 1: 3 wins (a wrongly grown rank[0] = 2 would win instead)
	if r := DSFind(t, d, 0); r != 3 {
		t.Fatalf("Find(0) = %d, want 3", r)
	}
}

// Bug (union_same_set_returns_false_and_keeps_count): merging two elements
// already together decremented the set count.
func TestDSUnionSameSetReturnsFalseAndKeepsCount(t *testing.T) {
	d, _ := disjointset.New(3)
	d.Union(0, 1)
	if ok, err := d.Union(1, 0); ok || err != nil {
		t.Fatalf("Union(1, 0) again = %v, %v", ok, err)
	}
	if size, _ := d.SizeOf(0); d.Count() != 2 || size != 2 {
		t.Fatalf("Count = %d SizeOf(0) = %d, want 2 and 2", d.Count(), size)
	}
}
