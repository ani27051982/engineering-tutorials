//go:build regression

// Regression tests: algorithms graphordering fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"testing"

	"tutorials/dsa/algorithms/graphordering/kosaraju"
	"tutorials/dsa/algorithms/graphordering/tarjan"
	"tutorials/dsa/algorithms/graphordering/topologicalsortdfs"
	"tutorials/dsa/algorithms/graphordering/topologicalsortkahn"
)

// This file replays algorithms/graphordering.json, which replaced the
// topological section of the old algorithms/graph.json (field "order"
// became "kahn").

// TestCoreFixtureGraphOrderingTopological replays "topological": "kahn"
// against Kahn's algorithm and "dfs" against the DFS version. Both are [] on
// a cycle.
func TestCoreFixtureGraphOrderingTopological(t *testing.T) {
	var f struct {
		Cases []struct {
			coreGraphCase
			Kahn json.RawMessage `json:"kahn"`
			DFS  json.RawMessage `json:"dfs"`
		} `json:"topological"`
	}
	loadFixture(t, "algorithms/graphordering.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no topological cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			order, err := topologicalsortkahn.TopologicalSort(c.N, c.Edges)
			coreCheckOutcome(t, "Kahn", order, err, c.Kahn)
			order, err = topologicalsortdfs.TopologicalSort(c.N, c.Edges)
			coreCheckOutcome(t, "DFS", order, err, c.DFS)
		})
	}
}

// TestCoreFixtureGraphOrderingSCC replays "strongly_connected_components"
// against Kosaraju and Tarjan (both return normalised groups).
func TestCoreFixtureGraphOrderingSCC(t *testing.T) {
	var f struct {
		Cases []struct {
			coreGraphCase
			Expected json.RawMessage `json:"expected"`
		} `json:"strongly_connected_components"`
	}
	loadFixture(t, "algorithms/graphordering.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no strongly_connected_components cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			groups, err := kosaraju.Kosaraju(c.N, c.Edges)
			coreCheckOutcome(t, "Kosaraju", groups, err, c.Expected)
			groups, err = tarjan.Tarjan(c.N, c.Edges)
			coreCheckOutcome(t, "Tarjan", groups, err, c.Expected)
		})
	}
}
