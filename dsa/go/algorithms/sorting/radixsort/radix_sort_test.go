// Unit tests for radix_sort.go in the radixsort package.
//
// Author: Animesh Kumar Dubey

package radixsort

import (
	"math"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

// The shared contract in sortcheck is for generic sorts; RadixSort is
// int-only, so it is checked with the same helper through a wrapper.
func TestSharedContract(t *testing.T) { sortcheck.Contract(t, RadixSort) }

func TestContract(t *testing.T) {
	cases := map[string][]int{
		"empty":            {},
		"single":           {7},
		"multi-digit":      {170, 45, 75, 90, 802, 24, 2, 66},
		"negatives":        {-45, 3, -170, 0, 99, -1},
		"only negatives":   {-1, -100, -10, -1000},
		"all equal":        {5, 5, 5},
		"span exactly 10":  {10, 0, 5},
		"span exactly 9":   {9, 0, 5},
		"wide range":       {1_000_000_000, -1_000_000_000, 0, 999_999_999},
		"one large spread": {0, 100000},
	}
	for name, in := range cases {
		want := slices.Clone(in)
		slices.Sort(want)
		original := slices.Clone(in)
		if got := RadixSort(in); !slices.Equal(got, want) {
			t.Errorf("%s: got %v, want %v", name, got, want)
		}
		if !slices.Equal(in, original) {
			t.Errorf("%s: input mutated", name)
		}
	}
}

func TestSpanAboveMaxInt64(t *testing.T) {
	for _, in := range [][]int{
		{math.MaxInt, math.MinInt, 0},
		{5_000_000_000_000_000_000, 1, -5_000_000_000_000_000_000, 2, 12, -7},
	} {
		want := slices.Clone(in)
		slices.Sort(want)
		if got := RadixSort(in); !slices.Equal(got, want) {
			t.Errorf("RadixSort(%v) = %v, want %v", in, got, want)
		}
	}
}

func TestNilGivesEmptyNonNil(t *testing.T) {
	if got := RadixSort(nil); got == nil || len(got) != 0 {
		t.Fatalf("RadixSort(nil) = %#v", got)
	}
}

func TestByKeyIsStableWithNegativeKeys(t *testing.T) {
	type rec struct {
		key int
		tag string
	}
	in := []rec{{-5, "d"}, {3, "c"}, {-5, "b"}, {3, "a"}, {-15, "x"}}
	want := []rec{{-15, "x"}, {-5, "d"}, {-5, "b"}, {3, "c"}, {3, "a"}}
	if got := RadixSortByKey(in, func(r rec) int { return r.key }); !slices.Equal(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
}
