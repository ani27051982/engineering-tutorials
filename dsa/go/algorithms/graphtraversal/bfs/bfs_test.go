// Unit tests for bfs.go in the bfs package.
//
// Author: Animesh Kumar Dubey

package bfs

import (
	"errors"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestBFSOrderOnTree(t *testing.T) {
	// Undirected tree, children listed in insertion order:
	//       0
	//      / \
	//     1   2
	//    / \   \
	//   3   4   5
	edges := [][]int{{0, 1}, {0, 2}, {1, 3}, {1, 4}, {2, 5}}
	got, err := BFS(6, edges, false, 0)
	if err != nil || !slices.Equal(got, []int{0, 1, 2, 3, 4, 5}) {
		t.Fatalf("BFS = %v, %v", got, err)
	}
	// From a leaf, the walk goes up first: the undirected edge was appended
	// to both lists.
	if got, _ := BFS(6, edges, false, 4); !slices.Equal(got, []int{4, 1, 0, 3, 2, 5}) {
		t.Fatalf("BFS from 4 = %v", got)
	}
}

func TestBFSSkipsUnreachable(t *testing.T) {
	got, _ := BFS(4, [][]int{{0, 1}, {2, 3}}, true, 0)
	if !slices.Equal(got, []int{0, 1}) {
		t.Fatalf("BFS = %v", got)
	}
}

func TestBFSDirectedEdgesAreOneWay(t *testing.T) {
	got, _ := BFS(3, [][]int{{0, 1}, {2, 1}}, true, 1)
	if !slices.Equal(got, []int{1}) {
		t.Fatalf("BFS = %v", got)
	}
}

func TestBFSEnqueuesEachVertexOnce(t *testing.T) {
	// Complete graph with parallel edges: marking on dequeue would visit
	// vertices more than once.
	edges := [][]int{{0, 1}, {0, 2}, {1, 2}, {2, 1}, {0, 1}}
	got, _ := BFS(3, edges, false, 0)
	if !slices.Equal(got, []int{0, 1, 2}) {
		t.Fatalf("BFS = %v", got)
	}
}

func TestBFSValidatesInput(t *testing.T) {
	if _, err := BFS(2, nil, true, 2); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad source: %v", err)
	}
	if _, err := BFS(2, [][]int{{0, 5}}, true, 0); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad edge: %v", err)
	}
	if _, err := BFS(-1, nil, true, 0); !errors.Is(err, graphutil.ErrInvalidSize) {
		t.Errorf("bad n: %v", err)
	}
}
