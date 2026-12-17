//go:build integration

// Integration tests: algorithms core shortest paths agree.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"testing"

	"tutorials/dsa/algorithms/shortestpath/bellmanford"
	"tutorials/dsa/algorithms/shortestpath/dijkstra"
	"tutorials/dsa/algorithms/shortestpath/floydwarshall"
)

// coreRandomWeightedGraph returns n and a list of [u, v, w] edges with
// weights in [minW, maxW]; self-loops and parallel edges may occur.
func coreRandomWeightedGraph(rng *rand.Rand, minW, maxW int) (int, [][]int) {
	n := 1 + rng.Intn(9)
	m := rng.Intn(3 * n)
	edges := make([][]int, m)
	for i := range edges {
		edges[i] = []int{rng.Intn(n), rng.Intn(n), minW + rng.Intn(maxW-minW+1)}
	}
	return n, edges
}

// TestCoreBellmanFordDijkstraFloydWarshallAgree compares the three
// shortest-path lessons on seeded random graphs with non-negative weights:
// Bellman-Ford equals Dijkstra from every source (nil <-> -1), and row s of
// Floyd-Warshall equals both.
func TestCoreBellmanFordDijkstraFloydWarshallAgree(t *testing.T) {
	rng := rand.New(rand.NewSource(55))
	for trial := 0; trial < 200; trial++ {
		n, edges := coreRandomWeightedGraph(rng, 0, 20)
		directed := trial%2 == 0
		all, err := floydwarshall.FloydWarshall(n, edges, directed)
		if err != nil {
			t.Fatalf("FloydWarshall: %v", err)
		}
		for s := 0; s < n; s++ {
			dj, err1 := dijkstra.Dijkstra(n, edges, directed, s)
			bf, err2 := bellmanford.BellmanFord(n, edges, directed, s)
			if err1 != nil || err2 != nil {
				t.Fatalf("errors: %v, %v", err1, err2)
			}
			for v := 0; v < n; v++ {
				bfv, fwv := -1, -1
				if bf[v] != nil {
					bfv = *bf[v]
				}
				if all[s][v] != nil {
					fwv = *all[s][v]
				}
				if dj[v] != bfv || dj[v] != fwv {
					t.Fatalf("n=%d edges=%v directed=%v s=%d v=%d: Dijkstra %d, Bellman-Ford %d, Floyd-Warshall %d",
						n, edges, directed, s, v, dj[v], bfv, fwv)
				}
			}
		}
	}
}

// TestCoreNegativeWeightsBellmanFordAgreesWithFloydWarshall uses directed
// graphs with some negative weights: whenever Floyd-Warshall finds no
// negative cycle, Bellman-Ford from every source must match its rows.
func TestCoreNegativeWeightsBellmanFordAgreesWithFloydWarshall(t *testing.T) {
	rng := rand.New(rand.NewSource(56))
	checked := 0
	for trial := 0; trial < 400; trial++ {
		n, edges := coreRandomWeightedGraph(rng, -3, 15)
		all, err := floydwarshall.FloydWarshall(n, edges, true)
		if err != nil {
			continue // a negative cycle somewhere: Floyd-Warshall gives no matrix
		}
		checked++
		for s := 0; s < n; s++ {
			bf, err := bellmanford.BellmanFord(n, edges, true, s)
			if err != nil {
				t.Fatalf("Bellman-Ford found a negative cycle Floyd-Warshall missed: %v", edges)
			}
			assertCoreSameDistances(t, bf, all[s])
		}
	}
	if checked < 50 {
		t.Fatalf("only %d graphs without negative cycles; the generator needs tuning", checked)
	}
}

// assertCoreSameDistances compares two distance rows where nil = unreachable.
func assertCoreSameDistances(t *testing.T, a, b []*int) {
	t.Helper()
	for v := range a {
		if (a[v] == nil) != (b[v] == nil) || (a[v] != nil && *a[v] != *b[v]) {
			t.Fatalf("vertex %d differs", v)
		}
	}
}
