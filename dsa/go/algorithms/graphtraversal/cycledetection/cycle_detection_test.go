// Unit tests for cycle_detection.go in the cycledetection package.
//
// Author: Animesh Kumar Dubey

package cycledetection

import (
	"errors"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestHasCycle(t *testing.T) {
	tests := []struct {
		name     string
		n        int
		edges    [][]int
		directed bool
		want     bool
	}{
		{"empty graph", 0, nil, false, false},
		{"undirected tree", 4, [][]int{{0, 1}, {1, 2}, {1, 3}}, false, false},
		{"undirected single edge", 2, [][]int{{0, 1}}, false, false},
		{"undirected triangle", 3, [][]int{{0, 1}, {1, 2}, {2, 0}}, false, true},
		{"undirected self-loop", 1, [][]int{{0, 0}}, false, true},
		{"undirected parallel edges", 2, [][]int{{0, 1}, {1, 0}}, false, true},
		{"undirected cycle in later component", 5, [][]int{{0, 1}, {2, 3}, {3, 4}, {4, 2}}, false, true},
		{"directed diamond", 4, [][]int{{0, 1}, {0, 2}, {1, 3}, {2, 3}}, true, false},
		{"directed triangle", 3, [][]int{{0, 1}, {1, 2}, {2, 0}}, true, true},
		{"directed self-loop", 1, [][]int{{0, 0}}, true, true},
		{"directed two-cycle", 2, [][]int{{0, 1}, {1, 0}}, true, true},
		{"directed parallel edges are not a cycle", 2, [][]int{{0, 1}, {0, 1}}, true, false},
		{"directed cycle unreachable from 0", 4, [][]int{{0, 1}, {2, 3}, {3, 2}}, true, true},
		{"directed cross edge to finished vertex", 4, [][]int{{0, 1}, {2, 1}, {2, 3}, {3, 0}}, true, false},
		{"weights ignored", 2, [][]int{{0, 1, -5}}, true, false},
	}
	for _, tc := range tests {
		got, err := HasCycle(tc.n, tc.edges, tc.directed)
		if err != nil || got != tc.want {
			t.Errorf("%s: got (%v, %v), want %v", tc.name, got, err, tc.want)
		}
	}
}

func TestHasCycleValidatesInput(t *testing.T) {
	if _, err := HasCycle(2, [][]int{{0, 5}}, true); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad endpoint: %v", err)
	}
	if _, err := HasCycle(-1, nil, false); !errors.Is(err, graphutil.ErrInvalidSize) {
		t.Errorf("negative n: %v", err)
	}
	if _, err := HasCycle(2, [][]int{{0}}, false); !errors.Is(err, graphutil.ErrMalformedEdge) {
		t.Errorf("malformed edge: %v", err)
	}
}

func TestUndirectedMatchesEdgeCountRule(t *testing.T) {
	// A simple undirected graph is a forest iff E = V - components; check a
	// path (forest) and the path plus one closing edge.
	path := [][]int{{0, 1}, {1, 2}, {2, 3}, {3, 4}}
	if got, _ := HasCycle(5, path, false); got {
		t.Fatal("path reported as cyclic")
	}
	if got, _ := HasCycle(5, append(path, []int{4, 0}), false); !got {
		t.Fatal("ring reported as acyclic")
	}
}
