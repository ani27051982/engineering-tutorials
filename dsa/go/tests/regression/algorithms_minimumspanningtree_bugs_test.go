//go:build regression

// Regression tests: algorithms minimumspanningtree bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/minimumspanningtree/kruskal"
	"tutorials/dsa/algorithms/minimumspanningtree/prim"
)

// Named bug tests for the minimum spanning tree lessons.

// An unstable sort may accept [0, 1, 1] before [2, 3, 1]: still minimal, but
// not the deterministic answer every language must agree on.
func TestCoreKruskalKeepsInputOrderOnTies(t *testing.T) {
	edges := [][]int{{2, 3, 1}, {0, 1, 1}, {1, 2, 2}, {0, 2, 2}, {0, 3, 5}}
	got, err := kruskal.Kruskal(4, edges)
	if err != nil {
		t.Fatal(err)
	}
	assertJSONEqual(t, "Kruskal", got, [][]int{{2, 3, 1}, {0, 1, 1}, {1, 2, 2}})
}

// Growing only from vertex 0 silently drops the other components.
func TestCorePrimSpansEveryComponent(t *testing.T) {
	got, err := prim.Prim(5, [][]int{{0, 1, 3}, {3, 4, 1}})
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != 2 || coreMSTTotal(got) != 4 {
		t.Fatalf("Prim = %v, want 2 edges of total 4", got)
	}
}

// A cheap negative self-loop must never be chosen by either algorithm.
func TestCoreMSTIgnoresNegativeSelfLoop(t *testing.T) {
	edges := [][]int{{0, 0, -5}, {0, 1, 2}, {1, 2, 2}}
	k, _ := kruskal.Kruskal(3, edges)
	p, _ := prim.Prim(3, edges)
	for name, tree := range map[string][][]int{"Kruskal": k, "Prim": p} {
		if len(tree) != 2 || coreMSTTotal(tree) != 4 {
			t.Errorf("%s = %v, want 2 edges of total 4", name, tree)
		}
	}
}

// Without the stale-entry check, a vertex reached by two heap entries is
// added twice (too many edges, a cycle).
func TestCorePrimSkipsStaleHeapEntries(t *testing.T) {
	edges := [][]int{{0, 1, 10}, {1, 2, 10}, {2, 3, 1}, {3, 4, 1}, {4, 5, 1}, {0, 5, 2}, {1, 4, 3}}
	got, err := prim.Prim(6, edges)
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != 5 || coreMSTTotal(got) != 8 || !coreMSTIsForest(6, got) {
		t.Fatalf("Prim = %v, want 5 acyclic edges of total 8", got)
	}
	parallel, _ := prim.Prim(2, [][]int{{0, 1, 9}, {1, 0, 4}, {0, 1, 6}})
	assertJSONEqual(t, "Prim parallel edges", parallel, [][]int{{0, 1, 4}})
}
