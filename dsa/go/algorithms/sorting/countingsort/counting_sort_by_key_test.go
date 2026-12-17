// Unit tests for counting_sort_by_key.go in the countingsort package.
//
// Author: Animesh Kumar Dubey

package countingsort

import (
	"slices"
	"testing"
)

type rec struct {
	key int
	tag string
}

func recKey(r rec) int { return r.key }

func TestByKeyIsStable(t *testing.T) {
	in := []rec{{3, "z"}, {-1, "y"}, {3, "x"}, {0, "w"}, {-1, "v"}}
	want := []rec{{-1, "y"}, {-1, "v"}, {0, "w"}, {3, "z"}, {3, "x"}}
	if got := CountingSortByKey(in, recKey); !slices.Equal(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
}

func TestByKeyMatchesCountingSortOnInts(t *testing.T) {
	in := []int{5, -2, 9, 0, 5, -2, 7}
	id := func(x int) int { return x }
	if got, want := CountingSortByKey(in, id), CountingSort(in); !slices.Equal(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
}

func TestByKeyEmptyIsNonNil(t *testing.T) {
	if got := CountingSortByKey[rec](nil, recKey); got == nil || len(got) != 0 {
		t.Fatalf("got %#v", got)
	}
}

func TestByKeyDoesNotMutate(t *testing.T) {
	in := []rec{{2, "a"}, {1, "b"}}
	_ = CountingSortByKey(in, recKey)
	if !slices.Equal(in, []rec{{2, "a"}, {1, "b"}}) {
		t.Fatalf("input mutated: %v", in)
	}
}
