// Unit tests for bellman_ford.go in the bellmanford package.
//
// Author: Animesh Kumar Dubey

package bellmanford

import (
	"errors"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

// values turns the result into ints, with none standing for nil so tables
// stay readable.
func values(dist []*int) []int {
	out := make([]int, len(dist))
	for i, d := range dist {
		if d == nil {
			out[i] = none
		} else {
			out[i] = *d
		}
	}
	return out
}

// none stands for a nil (unreachable) distance in the tables below.
const none = -999

func TestBellmanFord(t *testing.T) {
	tests := []struct {
		name     string
		n        int
		edges    [][]int
		directed bool
		source   int
		want     []int
	}{
		{"single vertex", 1, nil, true, 0, []int{0}},
		{"negative edge, no cycle", 4, [][]int{{0, 1, 4}, {0, 2, 5}, {1, 2, -3}, {2, 3, 2}}, true, 0, []int{0, 4, 1, 3}},
		{"negative distance is real", 2, [][]int{{0, 1, -1}}, true, 0, []int{0, -1}},
		{"unreachable is nil", 3, [][]int{{0, 1, 2}}, true, 0, []int{0, 2, none}},
		{"edges backwards need passes", 4, [][]int{{2, 3, 1}, {1, 2, 1}, {0, 1, 1}}, true, 0, []int{0, 1, 2, 3}},
		{"undirected positive", 3, [][]int{{0, 1, 7}, {1, 2}}, false, 2, []int{8, 1, 0}},
		{"zero-weight cycle", 3, [][]int{{0, 1, 1}, {1, 2, 0}, {2, 1, 0}}, true, 0, []int{0, 1, 1}},
		{"unreachable negative cycle ignored", 4, [][]int{{0, 1, 1}, {2, 3, -1}, {3, 2, -1}}, true, 0, []int{0, 1, none, none}},
		{"large distances", 3, [][]int{{0, 1, 3_000_000_000}, {1, 2, 3_000_000_000}}, true, 0, []int{0, 3_000_000_000, 6_000_000_000}},
	}
	for _, tc := range tests {
		got, err := BellmanFord(tc.n, tc.edges, tc.directed, tc.source)
		if err != nil {
			t.Errorf("%s: unexpected error %v", tc.name, err)
			continue
		}
		if g := values(got); !slices.Equal(g, tc.want) {
			t.Errorf("%s: got %v, want %v", tc.name, g, tc.want)
		}
	}
}

func TestNegativeCycles(t *testing.T) {
	tests := []struct {
		name     string
		n        int
		edges    [][]int
		directed bool
	}{
		{"reachable cycle", 4, [][]int{{0, 1, 1}, {1, 2, -1}, {2, 3, -1}, {3, 1, -1}}, true},
		{"negative self-loop", 2, [][]int{{0, 1, 3}, {1, 1, -1}}, true},
		{"undirected negative edge", 3, [][]int{{0, 1, 2}, {1, 2, -1}}, false},
	}
	for _, tc := range tests {
		if _, err := BellmanFord(tc.n, tc.edges, tc.directed, 0); !errors.Is(err, ErrNegativeCycle) {
			t.Errorf("%s: error = %v, want ErrNegativeCycle", tc.name, err)
		}
	}
}

func TestValidation(t *testing.T) {
	if _, err := BellmanFord(2, nil, true, 5); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad source: %v", err)
	}
	if _, err := BellmanFord(2, [][]int{{0, 2, 1}}, true, 0); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad edge: %v", err)
	}
	if _, err := BellmanFord(0, nil, true, 0); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("empty graph has no valid source: %v", err)
	}
}
