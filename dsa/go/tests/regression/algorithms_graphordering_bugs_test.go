//go:build regression

// Regression tests: algorithms graphordering bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/graphordering/kosaraju"
	"tutorials/dsa/algorithms/graphordering/tarjan"
	"tutorials/dsa/algorithms/graphordering/topologicalsortdfs"
	"tutorials/dsa/algorithms/graphordering/topologicalsortkahn"
)

// Named bug tests for the graph ordering lessons.

// A stack instead of a FIFO queue still gives a valid order, but not the
// one the contract (and every other language) produces.
func TestCoreKahnUsesFIFOQueue(t *testing.T) {
	order, err := topologicalsortkahn.TopologicalSort(5, [][]int{{3, 4}, {1, 4}, {3, 0}, {1, 2}, {0, 2}})
	if err != nil {
		t.Fatal(err)
	}
	assertJSONEqual(t, "Kahn", order, []int{1, 3, 4, 0, 2})
}

// Returning the post-order without reversing it puts every edge backwards.
func TestCoreTopologicalDFSReversesPostOrder(t *testing.T) {
	chain, _ := topologicalsortdfs.TopologicalSort(4, [][]int{{0, 1}, {1, 2}, {2, 3}})
	assertJSONEqual(t, "chain", chain, []int{0, 1, 2, 3})
	isolated, _ := topologicalsortdfs.TopologicalSort(3, nil)
	assertJSONEqual(t, "no edges", isolated, []int{2, 1, 0})
}

// A plain visited flag cannot see a back edge, so cycles slip through.
func TestCoreTopologicalDFSDetectsCycleViaGreyVertex(t *testing.T) {
	for _, edges := range [][][]int{
		{{0, 1}, {2, 3}, {3, 2}}, // cycle not reachable from 0
		{{0, 1}, {1, 1}, {1, 2}}, // self-loop
	} {
		order, err := topologicalsortdfs.TopologicalSort(4, edges)
		if err != nil || len(order) != 0 {
			t.Errorf("edges %v: got %v, %v; want []", edges, order, err)
		}
	}
}

// Lowering low[u] through a vertex that already belongs to a finished SCC
// merges two components that are not strongly connected.
func TestCoreTarjanLowLinkOnlyThroughOnStackVertices(t *testing.T) {
	got, _ := tarjan.Tarjan(6, [][]int{{3, 4}, {4, 3}, {0, 1}, {1, 2}, {2, 0}, {2, 3}, {5, 5}})
	assertJSONEqual(t, "two cycles joined one way", got, [][]int{{0, 1, 2}, {3, 4}, {5}})
	got, _ = tarjan.Tarjan(5, [][]int{{4, 2}, {2, 4}, {1, 3}, {3, 1}, {0, 4}})
	assertJSONEqual(t, "discovered from a high vertex", got, [][]int{{0}, {1, 3}, {2, 4}})
}

// Running Kosaraju's second pass on the original graph leaks from a source
// component into everything downstream.
func TestCoreKosarajuSecondPassOnTransposedGraph(t *testing.T) {
	edges := [][]int{{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 5}, {5, 3}, {6, 5}, {6, 7}, {7, 6}}
	got, _ := kosaraju.Kosaraju(8, edges)
	assertJSONEqual(t, "classic", got, [][]int{{0, 1, 2}, {3, 4, 5}, {6, 7}})
}
