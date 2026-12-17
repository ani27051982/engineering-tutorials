// Unit tests for prim.go in the prim package.
//
// Author: Animesh Kumar Dubey

package prim

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func total(tree [][]int) int {
	sum := 0
	for _, e := range tree {
		sum += e[2]
	}
	return sum
}

func TestPrim(t *testing.T) {
	tests := []struct {
		name  string
		n     int
		edges [][]int
		want  [][]int // exact, with this implementation's tie-breaks
	}{
		{"empty graph", 0, nil, [][]int{}},
		{"single vertex", 1, nil, [][]int{}},
		{"classic", 5, [][]int{{0, 1, 2}, {0, 3, 6}, {1, 2, 3}, {1, 3, 8}, {1, 4, 5}, {2, 4, 7}, {3, 4, 9}},
			[][]int{{0, 1, 2}, {1, 2, 3}, {1, 4, 5}, {0, 3, 6}}},
		{"forest restarts at the smallest outside vertex", 5, [][]int{{3, 4, 1}, {0, 1, 3}},
			[][]int{{0, 1, 3}, {3, 4, 1}}},
		{"u is the tree side", 2, [][]int{{1, 0, 7}}, [][]int{{0, 1, 7}}},
		{"parallel edges keep the cheapest", 2, [][]int{{0, 1, 9}, {1, 0, 4}, {0, 1, 6}}, [][]int{{0, 1, 4}}},
		{"self-loop never chosen", 2, [][]int{{0, 0, -5}, {0, 1, 2}}, [][]int{{0, 1, 2}}},
		{"cheapest edge found late", 6, [][]int{{0, 1, 10}, {1, 2, 10}, {2, 3, 1}, {3, 4, 1}, {4, 5, 1}, {0, 5, 2}, {1, 4, 3}},
			[][]int{{0, 5, 2}, {5, 4, 1}, {4, 3, 1}, {3, 2, 1}, {4, 1, 3}}},
	}
	for _, tc := range tests {
		got, err := Prim(tc.n, tc.edges)
		if err != nil || !reflect.DeepEqual(got, tc.want) {
			t.Errorf("%s: got (%v, %v), want %v", tc.name, got, err, tc.want)
		}
	}
}

func TestEveryVertexJoinsOnce(t *testing.T) {
	edges := [][]int{{0, 1, 1}, {0, 1, 1}, {1, 2, 1}, {2, 0, 1}, {3, 4, 2}, {4, 3, 1}}
	got, _ := Prim(6, edges)
	joined := map[int]bool{}
	for _, e := range got {
		if joined[e[1]] {
			t.Fatalf("vertex %d joined twice: %v", e[1], got)
		}
		joined[e[1]] = true
	}
	// 6 vertices in 3 components ({0,1,2}, {3,4}, {5}) need 6 - 3 = 3 edges.
	if len(got) != 3 || total(got) != 3 {
		t.Fatalf("got %v (total %d)", got, total(got))
	}
}

func TestPrimValidatesInput(t *testing.T) {
	if _, err := Prim(2, [][]int{{0, 2, 1}}); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad edge: %v", err)
	}
	if _, err := Prim(-1, nil); !errors.Is(err, graphutil.ErrInvalidSize) {
		t.Errorf("negative n: %v", err)
	}
}
