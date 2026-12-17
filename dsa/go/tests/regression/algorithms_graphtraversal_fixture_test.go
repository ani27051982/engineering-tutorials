//go:build regression

// Regression tests: algorithms graphtraversal fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"testing"

	"tutorials/dsa/algorithms/graphtraversal/bfs"
	"tutorials/dsa/algorithms/graphtraversal/bipartitecheck"
	"tutorials/dsa/algorithms/graphtraversal/connectedcomponents"
	"tutorials/dsa/algorithms/graphtraversal/cycledetection"
	"tutorials/dsa/algorithms/graphtraversal/dfs"
)

// This file replays algorithms/graphtraversal.json, which replaced the
// traversal section of the old algorithms/graph.json (its cases were copied
// over with identical values).

// TestCoreFixtureGraphTraversal replays "traversal" against BFS and DFS.
// "error" cases have both fields "error".
func TestCoreFixtureGraphTraversal(t *testing.T) {
	var f struct {
		Cases []struct {
			coreGraphCase
			BFS json.RawMessage `json:"bfs"`
			DFS json.RawMessage `json:"dfs"`
		} `json:"traversal"`
	}
	loadFixture(t, "algorithms/graphtraversal.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no traversal cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			order, err := bfs.BFS(c.N, c.Edges, c.Directed, c.Source)
			coreCheckOutcome(t, "BFS", order, err, c.BFS)
			order, err = dfs.DFS(c.N, c.Edges, c.Directed, c.Source)
			coreCheckOutcome(t, "DFS", order, err, c.DFS)
		})
	}
}

// TestCoreFixtureGraphTraversalCycleDetection replays "cycle_detection".
func TestCoreFixtureGraphTraversalCycleDetection(t *testing.T) {
	var f struct {
		Cases []struct {
			coreGraphCase
			Expected json.RawMessage `json:"expected"`
		} `json:"cycle_detection"`
	}
	loadFixture(t, "algorithms/graphtraversal.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no cycle_detection cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			got, err := cycledetection.HasCycle(c.N, c.Edges, c.Directed)
			coreCheckOutcome(t, "HasCycle", got, err, c.Expected)
		})
	}
}

// TestCoreFixtureGraphTraversalConnectedComponents replays
// "connected_components" (the Go function already returns normalised groups).
func TestCoreFixtureGraphTraversalConnectedComponents(t *testing.T) {
	var f struct {
		Cases []struct {
			coreGraphCase
			Expected json.RawMessage `json:"expected"`
		} `json:"connected_components"`
	}
	loadFixture(t, "algorithms/graphtraversal.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no connected_components cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			got, err := connectedcomponents.ConnectedComponents(c.N, c.Edges)
			coreCheckOutcome(t, "ConnectedComponents", got, err, c.Expected)
		})
	}
}

// TestCoreFixtureGraphTraversalBipartite replays "bipartite": "expected"
// against IsBipartite and "coloring" against BipartiteColoring.
func TestCoreFixtureGraphTraversalBipartite(t *testing.T) {
	var f struct {
		Cases []struct {
			coreGraphCase
			Expected json.RawMessage `json:"expected"`
			Coloring json.RawMessage `json:"coloring"`
		} `json:"bipartite"`
	}
	loadFixture(t, "algorithms/graphtraversal.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no bipartite cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			ok, err := bipartitecheck.IsBipartite(c.N, c.Edges)
			coreCheckOutcome(t, "IsBipartite", ok, err, c.Expected)
			colour, err := bipartitecheck.BipartiteColoring(c.N, c.Edges)
			coreCheckOutcome(t, "BipartiteColoring", colour, err, c.Coloring)
		})
	}
}
