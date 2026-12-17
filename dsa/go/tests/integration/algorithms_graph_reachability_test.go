//go:build integration

// Integration tests: algorithms graph reachability.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graphtraversal/bfs"
	"tutorials/dsa/algorithms/graphtraversal/dfs"
	"tutorials/dsa/algorithms/shortestpath/dijkstra"
	"tutorials/dsa/algorithms/sorting/mergesort"
)

// TestTraversalsAgreeWithDijkstraReachability builds random graphs and checks
// three independent ideas of "reachable from the source": BFS (which runs on
// the tutorial queue), recursive DFS, and Dijkstra distances that are not -1.
func TestTraversalsAgreeWithDijkstraReachability(t *testing.T) {
	rng := rand.New(rand.NewSource(3))
	for trial := 0; trial < 50; trial++ {
		n := 1 + rng.Intn(12)
		directed := trial%2 == 0
		var edges [][]int
		for e := rng.Intn(2 * n); e > 0; e-- {
			edges = append(edges, []int{rng.Intn(n), rng.Intn(n), rng.Intn(10)})
		}
		source := rng.Intn(n)
		bfsOrder, err := bfs.BFS(n, edges, directed, source)
		if err != nil {
			t.Fatal(err)
		}
		dfsOrder, err := dfs.DFS(n, edges, directed, source)
		if err != nil {
			t.Fatal(err)
		}
		dist, err := dijkstra.Dijkstra(n, edges, directed, source)
		if err != nil {
			t.Fatal(err)
		}
		var reachable []int
		for v, d := range dist {
			if d != -1 {
				reachable = append(reachable, v)
			}
		}
		bfsSet, dfsSet := mergesort.MergeSort(bfsOrder), mergesort.MergeSort(dfsOrder)
		if !slices.Equal(bfsSet, dfsSet) || !slices.Equal(bfsSet, reachable) {
			t.Fatalf("trial %d: BFS %v, DFS %v, Dijkstra-reachable %v", trial, bfsSet, dfsSet, reachable)
		}
		if bfsOrder[0] != source || dfsOrder[0] != source {
			t.Fatalf("trial %d: traversal must start at the source", trial)
		}
	}
}
