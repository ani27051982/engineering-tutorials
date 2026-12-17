// Unit tests for floyd_warshall.go in the floydwarshall package.
//
// Author: Animesh Kumar Dubey

package floydwarshall

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

// none marks an unreachable pair in the tables below.
const none = -999

func matrix(d [][]*int) [][]int {
	out := make([][]int, len(d))
	for i, row := range d {
		out[i] = make([]int, len(row))
		for j, v := range row {
			if v == nil {
				out[i][j] = none
			} else {
				out[i][j] = *v
			}
		}
	}
	return out
}

func TestFloydWarshall(t *testing.T) {
	tests := []struct {
		name     string
		n        int
		edges    [][]int
		directed bool
		want     [][]int
	}{
		{"empty graph", 0, nil, true, [][]int{}},
		{"single vertex", 1, nil, false, [][]int{{0}}},
		{"classic directed", 4, [][]int{{0, 1, 5}, {0, 3, 10}, {1, 2, 3}, {2, 3, 1}}, true,
			[][]int{{0, 5, 8, 9}, {none, 0, 3, 4}, {none, none, 0, 1}, {none, none, none, 0}}},
		{"undirected", 3, [][]int{{0, 1, 1}, {1, 2, 2}}, false,
			[][]int{{0, 1, 3}, {1, 0, 2}, {3, 2, 0}}},
		{"negative edge, no cycle", 3, [][]int{{0, 1, 4}, {1, 2, -2}, {0, 2, 3}}, true,
			[][]int{{0, 4, 2}, {none, 0, -2}, {none, none, 0}}},
		{"parallel edges keep minimum, positive self-loop ignored", 2, [][]int{{0, 1, 9}, {0, 1, 4}, {1, 1, 3}}, true,
			[][]int{{0, 4}, {none, 0}}},
		{"default weight", 2, [][]int{{0, 1}}, true, [][]int{{0, 1}, {none, 0}}},
	}
	for _, tc := range tests {
		got, err := FloydWarshall(tc.n, tc.edges, tc.directed)
		if err != nil {
			t.Errorf("%s: %v", tc.name, err)
			continue
		}
		if m := matrix(got); !reflect.DeepEqual(m, tc.want) {
			t.Errorf("%s: got %v, want %v", tc.name, m, tc.want)
		}
	}
}

func TestNegativeCycleAnywhereFails(t *testing.T) {
	tests := map[string]struct {
		n        int
		edges    [][]int
		directed bool
	}{
		"cycle":                    {3, [][]int{{0, 1, 1}, {1, 2, -1}, {2, 0, -1}}, true},
		"negative self-loop":       {2, [][]int{{0, 1, 1}, {1, 1, -1}}, true},
		"cycle unreachable from 0": {3, [][]int{{1, 2, -2}, {2, 1, 1}}, true},
		"undirected negative edge": {2, [][]int{{0, 1, -1}}, false},
	}
	for name, tc := range tests {
		if _, err := FloydWarshall(tc.n, tc.edges, tc.directed); !errors.Is(err, ErrNegativeCycle) {
			t.Errorf("%s: error = %v", name, err)
		}
	}
}

func TestValidation(t *testing.T) {
	if _, err := FloydWarshall(2, [][]int{{0, 2, 1}}, true); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad edge: %v", err)
	}
	if _, err := FloydWarshall(-1, nil, true); !errors.Is(err, graphutil.ErrInvalidSize) {
		t.Errorf("negative n: %v", err)
	}
}

func TestEmptyIsNonNil(t *testing.T) {
	if got, _ := FloydWarshall(0, nil, true); got == nil {
		t.Fatal("FloydWarshall(0) returned nil")
	}
}
