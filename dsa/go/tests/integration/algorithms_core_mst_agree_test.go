//go:build integration

// Integration tests: algorithms core mst agree.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"testing"

	"tutorials/dsa/algorithms/graphtraversal/connectedcomponents"
	"tutorials/dsa/algorithms/minimumspanningtree/kruskal"
	"tutorials/dsa/algorithms/minimumspanningtree/prim"
)

// coreTreeWeight sums the weights of [u, v, w] edges.
func coreTreeWeight(tree [][]int) int {
	total := 0
	for _, e := range tree {
		total += e[2]
	}
	return total
}

// TestCoreKruskalAndPrimGiveTheSameTotal runs both MST lessons on seeded
// random multigraphs (negative weights, ties, self-loops, several
// components): totals must match, and both forests must have
// n - components edges, with the components counted by the
// connectedcomponents lesson.
func TestCoreKruskalAndPrimGiveTheSameTotal(t *testing.T) {
	rng := rand.New(rand.NewSource(64))
	for trial := 0; trial < 300; trial++ {
		n := rng.Intn(12)
		var edges [][]int
		if n > 0 {
			for i := rng.Intn(3 * n); i > 0; i-- {
				edges = append(edges, []int{rng.Intn(n), rng.Intn(n), rng.Intn(11) - 3})
			}
		}
		k, err1 := kruskal.Kruskal(n, edges)
		p, err2 := prim.Prim(n, edges)
		comps, err3 := connectedcomponents.ConnectedComponents(n, edges)
		if err1 != nil || err2 != nil || err3 != nil {
			t.Fatalf("errors: %v, %v, %v", err1, err2, err3)
		}
		if coreTreeWeight(k) != coreTreeWeight(p) {
			t.Fatalf("n=%d edges=%v: Kruskal total %d, Prim total %d", n, edges, coreTreeWeight(k), coreTreeWeight(p))
		}
		if want := n - len(comps); len(k) != want || len(p) != want {
			t.Fatalf("n=%d edges=%v: %d and %d edges, want %d", n, edges, len(k), len(p), want)
		}
	}
}
