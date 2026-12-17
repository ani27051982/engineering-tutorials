//go:build regression

// Regression tests: algorithms graphtraversal bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graphtraversal/bfs"
	"tutorials/dsa/algorithms/graphtraversal/bipartitecheck"
	"tutorials/dsa/algorithms/graphtraversal/cycledetection"
	"tutorials/dsa/algorithms/graphtraversal/dfs"
)

// Named bug tests for the graph traversal lessons.

// Marking a vertex seen when it is DEQUEUED lets parallel edges and cycles
// queue it twice, so it is visited twice.
func TestCoreBFSMarksSeenOnEnqueue(t *testing.T) {
	order, err := bfs.BFS(3, [][]int{{0, 0}, {0, 1}, {0, 1}, {1, 2}, {2, 0}}, false, 0)
	if err != nil || !slices.Equal(order, []int{0, 1, 2}) {
		t.Fatalf("BFS = %v, %v; want [0 1 2]", order, err)
	}
}

// An iterative DFS that pushes neighbours in edge order visits them in
// reverse; the contract is recursive pre-order in edge order.
func TestCoreDFSVisitsNeighboursInEdgeOrder(t *testing.T) {
	order, err := dfs.DFS(5, [][]int{{0, 3}, {0, 1}, {1, 4}, {3, 4}, {4, 2}}, true, 0)
	if err != nil || !slices.Equal(order, []int{0, 3, 4, 2, 1}) {
		t.Fatalf("DFS = %v, %v; want [0 3 4 2 1]", order, err)
	}
}

// Counting the edge you arrived by makes every undirected edge a cycle;
// skipping every edge back to the parent VERTEX misses parallel edges.
func TestCoreUndirectedCycleCheckSkipsOnlyTheArrivalEdge(t *testing.T) {
	if got, _ := cycledetection.HasCycle(2, [][]int{{0, 1}}, false); got {
		t.Error("a single undirected edge was reported as a cycle")
	}
	if got, _ := cycledetection.HasCycle(2, [][]int{{0, 1}, {0, 1}}, false); !got {
		t.Error("two parallel undirected edges were not reported as a cycle")
	}
}

// A single visited flag reports a cycle for any vertex reached twice, such as
// the bottom of a diamond or a cross edge to a finished vertex.
func TestCoreDirectedCycleCheckUsesOnStackNotVisited(t *testing.T) {
	for _, edges := range [][][]int{
		{{0, 1}, {0, 2}, {1, 3}, {2, 3}},
		{{0, 1}, {2, 1}, {2, 3}, {3, 0}},
	} {
		if got, _ := cycledetection.HasCycle(4, edges, true); got {
			t.Errorf("acyclic %v reported as cyclic", edges)
		}
	}
}

// Searching only from vertex 0 misses cycles elsewhere.
func TestCoreCycleCheckStartsFromEveryVertex(t *testing.T) {
	if got, _ := cycledetection.HasCycle(4, [][]int{{0, 1}, {2, 3}, {3, 2}}, true); !got {
		t.Error("directed cycle not reachable from 0 was missed")
	}
	if got, _ := cycledetection.HasCycle(6, [][]int{{0, 1}, {2, 3}, {3, 4}, {4, 2}}, false); !got {
		t.Error("undirected cycle in the second component was missed")
	}
}

// Colouring only the component of vertex 0 misses an odd cycle elsewhere.
func TestCoreBipartiteCheckCoversEveryComponent(t *testing.T) {
	edges := [][]int{{0, 1}, {2, 3}, {3, 4}, {4, 2}, {5, 2}}
	ok, err := bipartitecheck.IsBipartite(6, edges)
	if err != nil || ok {
		t.Fatalf("IsBipartite = %v, %v; want false", ok, err)
	}
	colour, _ := bipartitecheck.BipartiteColoring(6, edges)
	if len(colour) != 0 {
		t.Fatalf("BipartiteColoring = %v, want []", colour)
	}
}
