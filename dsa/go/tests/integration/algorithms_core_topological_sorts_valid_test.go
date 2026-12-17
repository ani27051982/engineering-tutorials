//go:build integration

// Integration tests: algorithms core topological sorts valid.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"testing"

	"tutorials/dsa/algorithms/graphordering/topologicalsortdfs"
	"tutorials/dsa/algorithms/graphordering/topologicalsortkahn"
	"tutorials/dsa/algorithms/graphtraversal/cycledetection"
)

// TestCoreBothTopologicalSortsGiveValidOrders runs Kahn's and the DFS
// topological sort on seeded random directed graphs. When the cycledetection
// lesson finds no cycle, both must return a permutation of 0..n-1 that
// respects every edge; when it finds one, both must return [].
func TestCoreBothTopologicalSortsGiveValidOrders(t *testing.T) {
	sorts := map[string]func(int, [][]int) ([]int, error){
		"Kahn": topologicalsortkahn.TopologicalSort,
		"DFS":  topologicalsortdfs.TopologicalSort,
	}
	rng := rand.New(rand.NewSource(17))
	acyclic := 0
	for trial := 0; trial < 300; trial++ {
		n := 1 + rng.Intn(10)
		var edges [][]int
		for i := rng.Intn(2 * n); i > 0; i-- {
			u, v := rng.Intn(n), rng.Intn(n)
			if trial%2 == 0 && u >= v {
				continue // half the graphs only have "upward" edges: DAGs
			}
			edges = append(edges, []int{u, v})
		}
		cyclic, err := cycledetection.HasCycle(n, edges, true)
		if err != nil {
			t.Fatal(err)
		}
		if !cyclic {
			acyclic++
		}
		for name, sortFn := range sorts {
			order, err := sortFn(n, edges)
			if err != nil {
				t.Fatal(err)
			}
			if cyclic {
				if len(order) != 0 {
					t.Fatalf("%s returned %v for cyclic %v", name, order, edges)
				}
				continue
			}
			if !coreIsTopologicalOrder(n, edges, order) {
				t.Fatalf("%s returned invalid order %v for %v", name, order, edges)
			}
		}
	}
	if acyclic < 100 {
		t.Fatalf("only %d acyclic graphs generated", acyclic)
	}
}

// coreIsTopologicalOrder reports whether order is a permutation of 0..n-1
// with u before v for every edge [u, v].
func coreIsTopologicalOrder(n int, edges [][]int, order []int) bool {
	if len(order) != n {
		return false
	}
	pos := make([]int, n)
	for i := range pos {
		pos[i] = -1
	}
	for i, v := range order {
		if v < 0 || v >= n || pos[v] != -1 {
			return false
		}
		pos[v] = i
	}
	for _, e := range edges {
		if pos[e[0]] >= pos[e[1]] {
			return false
		}
	}
	return true
}
