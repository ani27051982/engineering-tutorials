//go:build integration

package integration

import (
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graph"
	"tutorials/dsa/algorithms/sorting"
)

// TestTraversalsAgreeWithDijkstraReachability builds random graphs and checks
// three independent ideas of "reachable from the source": BFS (which runs on
// the tutorial queue), recursive DFS, and Dijkstra distances that are not -1.
func TestTraversalsAgreeWithDijkstraReachability(t *testing.T) {
	rng := rand.New(rand.NewSource(3))
	for trial := 0; trial < 50; trial++ {
		n := 1 + rng.Intn(12)
		directed := trial%2 == 0
		g, err := graph.New(n, directed)
		if err != nil {
			t.Fatal(err)
		}
		for e := rng.Intn(2 * n); e > 0; e-- {
			if err := g.AddWeightedEdge(rng.Intn(n), rng.Intn(n), rng.Intn(10)); err != nil {
				t.Fatal(err)
			}
		}
		source := rng.Intn(n)
		bfs, _ := g.BFS(source)
		dfs, _ := g.DFS(source)
		dist, err := g.Dijkstra(source)
		if err != nil {
			t.Fatal(err)
		}
		var reachable []int
		for v, d := range dist {
			if d != -1 {
				reachable = append(reachable, v)
			}
		}
		bfsSet, dfsSet := sorting.MergeSort(bfs), sorting.MergeSort(dfs)
		if !slices.Equal(bfsSet, dfsSet) || !slices.Equal(bfsSet, reachable) {
			t.Fatalf("trial %d: BFS %v, DFS %v, Dijkstra-reachable %v", trial, bfsSet, dfsSet, reachable)
		}
		if bfs[0] != source || dfs[0] != source {
			t.Fatalf("trial %d: traversal must start at the source", trial)
		}
	}
}

// TestTopologicalOrderRespectsEveryEdge checks Kahn's output against the
// definition on a random DAG (edges only go from a lower to a higher id, so
// there is never a cycle).
func TestTopologicalOrderRespectsEveryEdge(t *testing.T) {
	rng := rand.New(rand.NewSource(5))
	const n = 15
	g, _ := graph.New(n, true)
	var edges [][2]int
	for i := 0; i < 40; i++ {
		u, v := rng.Intn(n), rng.Intn(n)
		if u == v {
			continue
		}
		u, v = min(u, v), max(u, v)
		_ = g.AddEdge(u, v)
		edges = append(edges, [2]int{u, v})
	}
	order, err := g.TopologicalSort()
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
