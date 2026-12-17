//go:build regression

// Regression tests: algorithms minimumspanningtree fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/minimumspanningtree/kruskal"
	"tutorials/dsa/algorithms/minimumspanningtree/prim"
)

// coreMSTNormalise maps each edge to [min(u,v), max(u,v), w] and sorts the
// list lexicographically, so two spanning forests can be compared as edge
// sets regardless of orientation and order.
func coreMSTNormalise(tree [][]int) [][]int {
	out := make([][]int, len(tree))
	for i, e := range tree {
		out[i] = []int{min(e[0], e[1]), max(e[0], e[1]), e[2]}
	}
	slices.SortFunc(out, func(a, b []int) int { return slices.Compare(a, b) })
	return out
}

// coreMSTTotal sums the weights of a list of [u, v, w] edges.
func coreMSTTotal(tree [][]int) int {
	total := 0
	for _, e := range tree {
		total += e[2]
	}
	return total
}

// TestCoreFixtureMinimumSpanningTree replays minimumspanningtree.json "mst".
// Kruskal must match "kruskal_edges" exactly (order and orientation). Prim
// must match the total weight and edge count, and the normalised edge set
// when the MST is unique (otherwise it may pick another tree of equal
// weight).
func TestCoreFixtureMinimumSpanningTree(t *testing.T) {
	var f struct {
		Cases []struct {
			Name            string          `json:"name"`
			N               int             `json:"n"`
			Edges           [][]int         `json:"edges"`
			TotalWeight     json.RawMessage `json:"total_weight"`
			EdgeCount       json.RawMessage `json:"edge_count"`
			KruskalEdges    json.RawMessage `json:"kruskal_edges"`
			MSTUnique       json.RawMessage `json:"mst_unique"`
			NormalisedEdges json.RawMessage `json:"normalised_edges"`
		} `json:"mst"`
	}
	loadFixture(t, "algorithms/minimumspanningtree.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no mst cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			k, kErr := kruskal.Kruskal(c.N, c.Edges)
			p, pErr := prim.Prim(c.N, c.Edges)
			if coreIsError(c.KruskalEdges) {
				if kErr == nil || pErr == nil {
					t.Fatalf("want errors, got Kruskal %v (%v), Prim %v (%v)", k, kErr, p, pErr)
				}
				return
			}
			if kErr != nil || pErr != nil {
				t.Fatalf("unexpected errors: Kruskal %v, Prim %v", kErr, pErr)
			}
			var total, count int
			var unique bool
			coreDecode(t, c.TotalWeight, &total)
			coreDecode(t, c.EdgeCount, &count)
			coreDecode(t, c.MSTUnique, &unique)

			coreCheckOutcome(t, "Kruskal edges", k, nil, c.KruskalEdges)
			if coreMSTTotal(k) != total || len(k) != count {
				t.Errorf("Kruskal: total %d, %d edges; want %d, %d", coreMSTTotal(k), len(k), total, count)
			}
			if coreMSTTotal(p) != total || len(p) != count {
				t.Errorf("Prim: total %d, %d edges; want %d, %d", coreMSTTotal(p), len(p), total, count)
			}
			if unique {
				coreCheckOutcome(t, "Prim normalised edges", coreMSTNormalise(p), nil, c.NormalisedEdges)
			}
			coreCheckOutcome(t, "Kruskal normalised edges", coreMSTNormalise(k), nil, c.NormalisedEdges)
			if !coreMSTIsForest(c.N, p) {
				t.Errorf("Prim result %v contains a cycle", p)
			}
		})
	}
}

// coreMSTIsForest reports whether the edges form no cycle (checked with a
// tiny union-find, independent of the lessons' code).
func coreMSTIsForest(n int, tree [][]int) bool {
	parent := make([]int, n)
	for i := range parent {
		parent[i] = i
	}
	var find func(int) int
	find = func(x int) int {
		if parent[x] != x {
			parent[x] = find(parent[x])
		}
		return parent[x]
	}
	for _, e := range tree {
		a, b := find(e[0]), find(e[1])
		if a == b {
			return false
		}
		parent[a] = b
	}
	return true
}
