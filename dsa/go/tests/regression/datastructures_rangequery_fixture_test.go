//go:build regression

// Regression tests: datastructures rangequery fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/rangequery"
)

// TestDSFixtureRangeQuerySegmentTree replays datastructures/rangequery.json
// key "segmenttree".
func TestDSFixtureRangeQuerySegmentTree(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/rangequery.json", "segmenttree", func(args DSArgs) (DSDispatcher, error) {
		st := rangequery.NewSegmentTree(args.Ints(0))
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "range_sum":
				return st.RangeSum(a.Int(0), a.Int(1))
			case "range_min":
				return st.RangeMin(a.Int(0), a.Int(1))
			case "update":
				return DSErrOnly(st.Update(a.Int(0), a.Int(1)))
			case "get":
				return st.Get(a.Int(0))
			case "size":
				return st.Size(), nil
			case "to_list":
				return st.ToSlice(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}

// TestDSFixtureRangeQueryFenwickTree replays datastructures/rangequery.json
// key "fenwicktree".
func TestDSFixtureRangeQueryFenwickTree(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/rangequery.json", "fenwicktree", func(args DSArgs) (DSDispatcher, error) {
		ft := rangequery.NewFenwickTree(args.Ints(0))
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "prefix_sum":
				return ft.PrefixSum(a.Int(0))
			case "range_sum":
				return ft.RangeSum(a.Int(0), a.Int(1))
			case "add":
				return DSErrOnly(ft.Add(a.Int(0), a.Int(1)))
			case "update":
				return DSErrOnly(ft.Update(a.Int(0), a.Int(1)))
			case "get":
				return ft.Get(a.Int(0))
			case "size":
				return ft.Size(), nil
			case "to_list":
				return ft.ToSlice(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}
