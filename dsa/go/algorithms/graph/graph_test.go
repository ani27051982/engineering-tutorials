package graph

import (
	"errors"
	"slices"
	"testing"
)

// mustGraph builds a graph from edge triples {u, v, w} (w optional) or fails
// the test.
func mustGraph(t *testing.T, n int, directed bool, edges ...[]int) *Graph {
	t.Helper()
	g, err := New(n, directed)
	if err != nil {
		t.Fatal(err)
	}
	for _, e := range edges {
		w := 1
		if len(e) > 2 {
			w = e[2]
		}
		if err := g.AddWeightedEdge(e[0], e[1], w); err != nil {
			t.Fatal(err)
		}
	}
	return g
}

func TestNewRejectsNegativeSize(t *testing.T) {
	if _, err := New(-1, true); !errors.Is(err, ErrInvalidSize) {
		t.Fatalf("New(-1) error = %v", err)
	}
	g, err := New(0, false)
	if err != nil || g.N() != 0 {
		t.Fatal("empty graph should be allowed")
	}
}

func TestAddEdgeValidatesVertices(t *testing.T) {
	g := mustGraph(t, 2, true)
	for _, e := range [][2]int{{-1, 0}, {0, 2}, {5, 5}} {
		if err := g.AddEdge(e[0], e[1]); !errors.Is(err, ErrVertexOutOfRange) {
			t.Errorf("AddEdge%v error = %v", e, err)
		}
	}
	for name, call := range map[string]func() error{
		"BFS":       func() error { _, err := g.BFS(2); return err },
		"DFS":       func() error { _, err := g.DFS(-1); return err },
		"Dijkstra":  func() error { _, err := g.Dijkstra(9); return err },
		"Neighbors": func() error { _, err := g.Neighbors(3); return err },
	} {
		if err := call(); !errors.Is(err, ErrVertexOutOfRange) {
			t.Errorf("%s error = %v", name, err)
		}
	}
}

func TestUndirectedEdgeAppendsToBothLists(t *testing.T) {
	g := mustGraph(t, 3, false, []int{0, 1, 5}, []int{2, 0})
	n0, _ := g.Neighbors(0)
	n1, _ := g.Neighbors(1)
	if !slices.Equal(n0, []Edge{{1, 5}, {2, 1}}) || !slices.Equal(n1, []Edge{{0, 5}}) {
		t.Fatalf("adjacency: 0=%v 1=%v", n0, n1)
	}
}

func TestBFSAndDFSOrder(t *testing.T) {
	// Undirected tree, children listed in insertion order:
	//       0
	//      / \
	//     1   2
	//    / \   \
	//   3   4   5
	g := mustGraph(t, 6, false, []int{0, 1}, []int{0, 2}, []int{1, 3}, []int{1, 4}, []int{2, 5})
	bfs, _ := g.BFS(0)
	dfs, _ := g.DFS(0)
	if !slices.Equal(bfs, []int{0, 1, 2, 3, 4, 5}) {
		t.Errorf("BFS = %v", bfs)
	}
	if !slices.Equal(dfs, []int{0, 1, 3, 4, 2, 5}) {
		t.Errorf("DFS = %v", dfs)
	}
}

func TestTraversalSkipsUnreachable(t *testing.T) {
	g := mustGraph(t, 4, true, []int{0, 1}, []int{2, 3})
	bfs, _ := g.BFS(0)
	dfs, _ := g.DFS(0)
	if !slices.Equal(bfs, []int{0, 1}) || !slices.Equal(dfs, []int{0, 1}) {
		t.Fatalf("BFS %v DFS %v", bfs, dfs)
	}
}

func TestDijkstra(t *testing.T) {
	g := mustGraph(t, 6, true,
		[]int{0, 1, 4}, []int{0, 2, 1}, []int{2, 1, 2}, []int{1, 3, 1}, []int{2, 3, 5}, []int{3, 4, 3})
	got, err := g.Dijkstra(0)
	if err != nil {
		t.Fatal(err)
	}
	// 1 via 2 (1+2=3) beats the direct edge 4; vertex 5 is unreachable.
	if !slices.Equal(got, []int{0, 3, 1, 4, 7, -1}) {
		t.Fatalf("Dijkstra = %v", got)
	}
}

func TestDijkstraRejectsNegativeWeights(t *testing.T) {
	g := mustGraph(t, 2, true, []int{0, 1, -1})
	if _, err := g.Dijkstra(0); !errors.Is(err, ErrNegativeWeight) {
		t.Fatalf("error = %v", err)
	}
}

func TestTopologicalSort(t *testing.T) {
	g := mustGraph(t, 6, true, []int{5, 2}, []int{5, 0}, []int{4, 0}, []int{4, 1}, []int{2, 3}, []int{3, 1})
	got, err := g.TopologicalSort()
	if err != nil || !slices.Equal(got, []int{4, 5, 2, 0, 3, 1}) {
		t.Fatalf("TopologicalSort = %v, %v", got, err)
	}
}

func TestTopologicalSortCycleReturnsEmpty(t *testing.T) {
	g := mustGraph(t, 3, true, []int{0, 1}, []int{1, 2}, []int{2, 0})
	got, err := g.TopologicalSort()
	if err != nil || got == nil || len(got) != 0 {
		t.Fatalf("TopologicalSort = %#v, %v; want empty slice", got, err)
	}
}

func TestTopologicalSortNeedsDirectedGraph(t *testing.T) {
	g := mustGraph(t, 2, false, []int{0, 1})
	if _, err := g.TopologicalSort(); !errors.Is(err, ErrNotDirected) {
		t.Fatalf("error = %v", err)
	}
}
