//go:build integration

// Integration tests: algorithms core scc agree.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"reflect"
	"testing"

	"tutorials/dsa/algorithms/graphordering/kosaraju"
	"tutorials/dsa/algorithms/graphordering/tarjan"
	"tutorials/dsa/algorithms/graphtraversal/bfs"
)

// TestCoreKosarajuAndTarjanGiveTheSameComponents compares the two SCC lessons
// on seeded random directed graphs, and checks the definition with BFS: two
// vertices share a component exactly when each reaches the other.
func TestCoreKosarajuAndTarjanGiveTheSameComponents(t *testing.T) {
	rng := rand.New(rand.NewSource(99))
	for trial := 0; trial < 200; trial++ {
		n := rng.Intn(10)
		var edges [][]int
		if n > 0 {
			for i := rng.Intn(2 * n); i > 0; i-- {
				edges = append(edges, []int{rng.Intn(n), rng.Intn(n)})
			}
		}
		k, err1 := kosaraju.Kosaraju(n, edges)
		tj, err2 := tarjan.Tarjan(n, edges)
		if err1 != nil || err2 != nil {
			t.Fatalf("errors: %v, %v", err1, err2)
		}
		if !reflect.DeepEqual(k, tj) {
			t.Fatalf("n=%d edges=%v: Kosaraju %v, Tarjan %v", n, edges, k, tj)
		}

		component := make([]int, n)
		for i, group := range k {
			for _, v := range group {
				component[v] = i
			}
		}
		reaches := make([][]bool, n)
		for s := 0; s < n; s++ {
			reaches[s] = make([]bool, n)
			order, _ := bfs.BFS(n, edges, true, s)
			for _, v := range order {
				reaches[s][v] = true
			}
		}
		for u := 0; u < n; u++ {
			for v := 0; v < n; v++ {
				mutual := reaches[u][v] && reaches[v][u]
				if mutual != (component[u] == component[v]) {
					t.Fatalf("edges=%v: %d and %d mutual=%v but components %v", edges, u, v, mutual, k)
				}
			}
		}
	}
}
