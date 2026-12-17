//go:build regression

// Regression tests: algorithms shortestpath fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"testing"

	"tutorials/dsa/algorithms/shortestpath/astar"
	"tutorials/dsa/algorithms/shortestpath/bellmanford"
	"tutorials/dsa/algorithms/shortestpath/dijkstra"
	"tutorials/dsa/algorithms/shortestpath/floydwarshall"
)

// This file replays algorithms/shortestpath.json, which replaced the
// shortest_path section of the old algorithms/graph.json.

// TestCoreFixtureShortestPathDijkstra replays "dijkstra" (-1 = unreachable,
// a negative weight is an error).
func TestCoreFixtureShortestPathDijkstra(t *testing.T) {
	var f struct {
		Cases []struct {
			coreGraphCase
			Distances json.RawMessage `json:"distances"`
		} `json:"dijkstra"`
	}
	loadFixture(t, "algorithms/shortestpath.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no dijkstra cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			dist, err := dijkstra.Dijkstra(c.N, c.Edges, c.Directed, c.Source)
			coreCheckOutcome(t, "Dijkstra", dist, err, c.Distances)
		})
	}
}

// TestCoreFixtureShortestPathBellmanFord replays "bellman_ford". A nil
// *int encodes as JSON null, which is the fixture's "unreachable".
func TestCoreFixtureShortestPathBellmanFord(t *testing.T) {
	var f struct {
		Cases []struct {
			coreGraphCase
			Distances json.RawMessage `json:"distances"`
		} `json:"bellman_ford"`
	}
	loadFixture(t, "algorithms/shortestpath.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no bellman_ford cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			dist, err := bellmanford.BellmanFord(c.N, c.Edges, c.Directed, c.Source)
			coreCheckOutcome(t, "BellmanFord", dist, err, c.Distances)
		})
	}
}

// TestCoreFixtureShortestPathFloydWarshall replays "floyd_warshall"
// (matrices with null for unreachable pairs, or "error").
func TestCoreFixtureShortestPathFloydWarshall(t *testing.T) {
	var f struct {
		Cases []struct {
			coreGraphCase
			Expected json.RawMessage `json:"expected"`
		} `json:"floyd_warshall"`
	}
	loadFixture(t, "algorithms/shortestpath.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no floyd_warshall cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			dist, err := floydwarshall.FloydWarshall(c.N, c.Edges, c.Directed)
			coreCheckOutcome(t, "FloydWarshall", dist, err, c.Expected)
		})
	}
}

// TestCoreFixtureShortestPathAStar replays "astar" (path length, -1 for no
// path, "error" for an endpoint outside the grid).
func TestCoreFixtureShortestPathAStar(t *testing.T) {
	var f struct {
		Cases []struct {
			Name     string          `json:"name"`
			Grid     []string        `json:"grid"`
			Start    [2]int          `json:"start"`
			Goal     [2]int          `json:"goal"`
			Expected json.RawMessage `json:"expected"`
		} `json:"astar"`
	}
	loadFixture(t, "algorithms/shortestpath.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no astar cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			got, err := astar.AStarGrid(c.Grid, c.Start, c.Goal)
			coreCheckOutcome(t, "AStarGrid", got, err, c.Expected)
		})
	}
}
