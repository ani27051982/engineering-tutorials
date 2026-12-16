//go:build regression

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/graphordering/topologicalsortkahn"
	"tutorials/dsa/algorithms/graphtraversal/bfs"
	"tutorials/dsa/algorithms/graphtraversal/dfs"
	"tutorials/dsa/algorithms/shortestpath/dijkstra"
)

// graphFixtureCase is the part shared by all three sections of
// algorithms/graph.json. Edges are [u, v] (weight 1) or [u, v, w] and are
// passed to the algorithms unchanged.
type graphFixtureCase struct {
	Name     string  `json:"name"`
	N        int     `json:"n"`
	Directed bool    `json:"directed"`
	Edges    [][]int `json:"edges"`
	Source   int     `json:"source"`
}

// TestFixtureGraph runs algorithms/graph.json against BFS and DFS
// (graphtraversal), Dijkstra (shortestpath) and Kahn's topological sort
// (graphordering).
func TestFixtureGraph(t *testing.T) {
	var f struct {
		Traversal []struct {
			graphFixtureCase
			BFS []int `json:"bfs"`
			DFS []int `json:"dfs"`
		} `json:"traversal"`
		ShortestPath []struct {
			graphFixtureCase
			Distances []int `json:"distances"`
		} `json:"shortest_path"`
		Topological []struct {
			graphFixtureCase
			Order []int `json:"order"`
		} `json:"topological"`
	}
	loadFixture(t, "algorithms/graph.json", &f)

	for _, c := range f.Traversal {
		t.Run("traversal/"+c.Name, func(t *testing.T) {
			bfsOrder, err := bfs.BFS(c.N, c.Edges, c.Directed, c.Source)
			if err != nil {
				t.Fatal(err)
			}
			dfsOrder, err := dfs.DFS(c.N, c.Edges, c.Directed, c.Source)
			if err != nil {
				t.Fatal(err)
			}
			assertJSONEqual(t, "BFS", bfsOrder, c.BFS)
			assertJSONEqual(t, "DFS", dfsOrder, c.DFS)
		})
	}
	for _, c := range f.ShortestPath {
		t.Run("shortest_path/"+c.Name, func(t *testing.T) {
			dist, err := dijkstra.Dijkstra(c.N, c.Edges, c.Directed, c.Source)
			if err != nil {
				t.Fatal(err)
			}
			assertJSONEqual(t, "Dijkstra", dist, c.Distances)
		})
	}
	for _, c := range f.Topological {
		t.Run("topological/"+c.Name, func(t *testing.T) {
			// Topological fixtures have no "directed" field: they are DAG
			// questions, and TopologicalSort always treats edges as directed.
			order, err := topologicalsortkahn.TopologicalSort(c.N, c.Edges)
			if err != nil {
				t.Fatal(err)
			}
			assertJSONEqual(t, "TopologicalSort", order, c.Order)
		})
	}
}
