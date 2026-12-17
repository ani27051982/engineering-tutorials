// Unit tests for dfs.go in the dfs package.
//
// Author: Animesh Kumar Dubey

package dfs

import (
	"errors"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestDFSOrderOnTree(t *testing.T) {
	// Same tree as the BFS test; DFS goes deep before wide.
	edges := [][]int{{0, 1}, {0, 2}, {1, 3}, {1, 4}, {2, 5}}
	got, err := DFS(6, edges, false, 0)
	if err != nil || !slices.Equal(got, []int{0, 1, 3, 4, 2, 5}) {
		t.Fatalf("DFS = %v, %v", got, err)
	}
}

func TestDFSSkipsUnreachable(t *testing.T) {
	got, _ := DFS(4, [][]int{{0, 1}, {2, 3}}, true, 0)
	if !slices.Equal(got, []int{0, 1}) {
		t.Fatalf("DFS = %v", got)
	}
}

func TestDFSHandlesCyclesAndSelfLoops(t *testing.T) {
	got, _ := DFS(3, [][]int{{0, 0}, {0, 1}, {1, 2}, {2, 0}}, true, 0)
	if !slices.Equal(got, []int{0, 1, 2}) {
		t.Fatalf("DFS = %v", got)
	}
}

func TestDFSLongPathDoesNotOverflow(t *testing.T) {
	const n = 100_000
	edges := make([][]int, 0, n-1)
	for v := 0; v+1 < n; v++ {
		edges = append(edges, []int{v, v + 1})
	}
	got, err := DFS(n, edges, true, 0)
	if err != nil || len(got) != n || got[n-1] != n-1 {
		t.Fatalf("DFS on a path of %d vertices: len %d, %v", n, len(got), err)
	}
}

func TestDFSValidatesInput(t *testing.T) {
	if _, err := DFS(2, nil, true, -1); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad source: %v", err)
	}
	if _, err := DFS(2, [][]int{{0}}, true, 0); !errors.Is(err, graphutil.ErrMalformedEdge) {
		t.Errorf("bad edge: %v", err)
	}
}
