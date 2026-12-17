//go:build regression

// Regression tests: datastructures disjointset fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/disjointset"
)

// TestDSFixtureDisjointSet replays datastructures/disjointset.json. The
// fixtures compare find() roots, so the union-by-rank tie rule must match.
func TestDSFixtureDisjointSet(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/disjointset.json", "cases", func(args DSArgs) (DSDispatcher, error) {
		d, err := disjointset.New(args.Int(0))
		if err != nil {
			return nil, err
		}
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "find":
				return d.Find(a.Int(0))
			case "union":
				return d.Union(a.Int(0), a.Int(1))
			case "connected":
				return d.Connected(a.Int(0), a.Int(1))
			case "count":
				return d.Count(), nil
			case "size_of":
				return d.SizeOf(a.Int(0))
			case "groups":
				return d.Groups(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}
