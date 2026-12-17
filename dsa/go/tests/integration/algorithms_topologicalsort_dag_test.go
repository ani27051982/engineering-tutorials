//go:build integration

// Integration tests: algorithms topologicalsort dag.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"testing"

	"tutorials/dsa/algorithms/graphordering/topologicalsortkahn"
)

// TestTopologicalOrderRespectsEveryEdge checks Kahn's output (which runs on
// the tutorial queue) against the definition on a random DAG: edges only go
// from a lower to a higher id, so there is never a cycle.
func TestTopologicalOrderRespectsEveryEdge(t *testing.T) {
	rng := rand.New(rand.NewSource(5))
	const n = 15
	var edges [][]int
	for i := 0; i < 40; i++ {
		u, v := rng.Intn(n), rng.Intn(n)
		if u == v {
			continue
		}
		edges = append(edges, []int{min(u, v), max(u, v)})
	}
	order, err := topologicalsortkahn.TopologicalSort(n, edges)
	if err != nil || len(order) != n {
		t.Fatalf("order = %v, %v", order, err)
	}
	position := make([]int, n)
	for i, v := range order {
		position[v] = i
	}
	for _, e := range edges {
		if position[e[0]] >= position[e[1]] {
			t.Fatalf("edge %v violated by order %v", e, order)
		}
	}
}
