//go:build regression

// Regression tests: datastructures graph fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/graph"
)

// DSGraphDispatcher maps the fixture's operations onto any graph.Graph.
func DSGraphDispatcher(g graph.Graph) DSDispatcher {
	return func(op string, a DSArgs) (any, error) {
		switch op {
		case "add_edge":
			return g.AddEdge(a.Int(0), a.Int(1))
		case "remove_edge":
			return g.RemoveEdge(a.Int(0), a.Int(1))
		case "has_edge":
			return g.HasEdge(a.Int(0), a.Int(1))
		case "neighbors":
			return g.Neighbors(a.Int(0))
		case "degree":
			return g.Degree(a.Int(0))
		case "in_degree":
			return g.InDegree(a.Int(0))
		case "edges":
			return g.Edges(), nil
		case "vertex_count":
			return g.VertexCount(), nil
		case "edge_count":
			return g.EdgeCount(), nil
		}
		return nil, unknown(op)
	}
}

// TestDSFixtureGraphAdjacencyList replays datastructures/graph.json against
// the adjacency list ...
func TestDSFixtureGraphAdjacencyList(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/graph.json", "cases", func(args DSArgs) (DSDispatcher, error) {
		g, err := graph.NewAdjacencyList(args.Int(0), args.Bool(1))
		if err != nil {
			return nil, err
		}
		return DSGraphDispatcher(g), nil
	})
}

// TestDSFixtureGraphAdjacencyMatrix ... and the same cases against the
// adjacency matrix: both representations must answer identically.
func TestDSFixtureGraphAdjacencyMatrix(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/graph.json", "cases", func(args DSArgs) (DSDispatcher, error) {
		g, err := graph.NewAdjacencyMatrix(args.Int(0), args.Bool(1))
		if err != nil {
			return nil, err
		}
		return DSGraphDispatcher(g), nil
	})
}
