//go:build integration

// Integration tests: datastructures disjointset bfs.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graphtraversal/bfs"
	"tutorials/dsa/datastructures/disjointset"
	"tutorials/dsa/datastructures/graph"
)

// TestDSDisjointSetGroupsMatchBFSComponents: union-find over the edges of a
// random undirected graph (stored in the graph data structure) must group
// exactly the vertices that BFS reaches from each other.
func TestDSDisjointSetGroupsMatchBFSComponents(t *testing.T) {
	rng := rand.New(rand.NewSource(61))
	for round := 0; round < 20; round++ {
		n := 1 + rng.Intn(40)
		g, _ := graph.NewAdjacencyList(n, false)
		d, _ := disjointset.New(n)
		for e := rng.Intn(n + 1); e > 0; e-- {
			u, v := rng.Intn(n), rng.Intn(n)
			if u != v {
				g.AddEdge(u, v)
				d.Union(u, v)
			}
		}
		edges := [][]int{}
		for _, e := range g.Edges() {
			edges = append(edges, []int{e[0], e[1]})
		}
		for _, group := range d.Groups() {
			reached, err := bfs.BFS(n, edges, false, group[0])
			if err != nil {
				t.Fatal(err)
			}
			slices.Sort(reached)
			if !slices.Equal(reached, group) {
				t.Fatalf("round %d: BFS from %d reaches %v, union-find group %v", round, group[0], reached, group)
			}
		}
		if d.Count() != len(d.Groups()) {
			t.Fatalf("Count %d, %d groups", d.Count(), len(d.Groups()))
		}
	}
}
