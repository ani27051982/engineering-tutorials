// Unit tests for bucket_sort.go in the bucketsort package.
//
// Author: Animesh Kumar Dubey

package bucketsort

import (
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestSharedContract(t *testing.T) { sortcheck.Contract(t, BucketSort) }

func TestSortsAndDoesNotMutate(t *testing.T) {
	cases := map[string][]int{
		"empty":              {},
		"single":             {42},
		"maximum twice":      {3, 9, 1, 9},
		"all equal":          {4, 4, 4, 4},
		"negatives":          {-7, 3, -1, 0, -7, 12},
		"wide range":         {1_000_000_000, -1_000_000_000, 5, -5},
		"skewed (worst-ish)": {1, 1, 1, 1, 1, 1, 1000000},
	}
	for name, in := range cases {
		want := slices.Clone(in)
		slices.Sort(want)
		original := slices.Clone(in)
		if got := BucketSort(in); !slices.Equal(got, want) {
			t.Errorf("%s: got %v, want %v", name, got, want)
		}
		if !slices.Equal(in, original) {
			t.Errorf("%s: input mutated", name)
		}
	}
}

func TestNilGivesEmptyNonNil(t *testing.T) {
	if got := BucketSort(nil); got == nil || len(got) != 0 {
		t.Fatalf("BucketSort(nil) = %#v", got)
	}
}

func TestMaximumGoesToLastBucket(t *testing.T) {
	// The bucket formula must keep every index in [0, n-1].
	xs := []int{0, 10, 10}
	n, low, width := len(xs), 0, 10-0+1
	for _, x := range xs {
		if b := (x - low) * n / width; b < 0 || b >= n {
			t.Fatalf("value %d maps to bucket %d of %d", x, b, n)
		}
	}
	if got := BucketSort(xs); !slices.Equal(got, []int{0, 10, 10}) {
		t.Fatalf("got %v", got)
	}
}

func TestRandomAgainstStdlib(t *testing.T) {
	rng := rand.New(rand.NewSource(3))
	for trial := 0; trial < 200; trial++ {
		in := make([]int, rng.Intn(60))
		for i := range in {
			in[i] = rng.Intn(1001) - 500
		}
		want := slices.Clone(in)
		slices.Sort(want)
		if got := BucketSort(in); !slices.Equal(got, want) {
			t.Fatalf("BucketSort(%v) = %v", in, got)
		}
	}
}

func TestByKeyIsStable(t *testing.T) {
	type rec struct {
		key int
		tag string
	}
	in := []rec{{2, "z"}, {1, "y"}, {2, "x"}, {1, "w"}}
	want := []rec{{1, "y"}, {1, "w"}, {2, "z"}, {2, "x"}}
	if got := BucketSortByKey(in, func(r rec) int { return r.key }); !slices.Equal(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
}
