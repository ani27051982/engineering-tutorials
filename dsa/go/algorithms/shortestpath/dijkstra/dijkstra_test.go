// Unit tests for dijkstra.go in the dijkstra package.
//
// Author: Animesh Kumar Dubey

package dijkstra

import (
	"errors"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestDijkstra(t *testing.T) {
	edges := [][]int{{0, 1, 4}, {0, 2, 1}, {2, 1, 2}, {1, 3, 1}, {2, 3, 5}, {3, 4, 3}}
	got, err := Dijkstra(6, edges, true, 0)
	if err != nil {
		t.Fatal(err)
	}
	// 1 via 2 (1+2=3) beats the direct edge 4; vertex 5 is unreachable.
	if !slices.Equal(got, []int{0, 3, 1, 4, 7, -1}) {
		t.Fatalf("Dijkstra = %v", got)
	}
}

func TestDijkstraUndirectedAndDefaultWeight(t *testing.T) {
	// [u, v] weighs 1; undirected edges can be used both ways.
	got, _ := Dijkstra(4, [][]int{{1, 0}, {1, 2, 5}, {2, 3}}, false, 3)
	if !slices.Equal(got, []int{7, 6, 1, 0}) {
		t.Fatalf("Dijkstra = %v", got)
	}
}

func TestDijkstraZeroWeightsAndStaleEntries(t *testing.T) {
	// 0->1 is pushed with 10 first, then improved to 0 via 2: the stale 10
	// must be skipped, not relaxed from.
	edges := [][]int{{0, 1, 10}, {0, 2, 0}, {2, 1, 0}, {1, 3, 1}}
	got, _ := Dijkstra(4, edges, true, 0)
	if !slices.Equal(got, []int{0, 0, 0, 1}) {
		t.Fatalf("Dijkstra = %v", got)
	}
}

func TestDijkstraRejectsNegativeWeights(t *testing.T) {
	if _, err := Dijkstra(2, [][]int{{0, 1, -1}}, true, 0); !errors.Is(err, ErrNegativeWeight) {
		t.Fatalf("error = %v", err)
	}
}

func TestDijkstraValidatesInput(t *testing.T) {
	if _, err := Dijkstra(2, nil, true, 9); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad source: %v", err)
	}
	if _, err := Dijkstra(2, [][]int{{0, 3, 1}}, true, 0); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad edge: %v", err)
	}
}
