// Unit tests for shell_sort.go in the shellsort package.
//
// Author: Animesh Kumar Dubey

package shellsort

import (
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestContract(t *testing.T) { sortcheck.Contract(t, ShellSort[int]) }

func TestWorksOnStrings(t *testing.T) { sortcheck.Strings(t, ShellSort[string]) }

func TestLongRandomInputsWithWideValues(t *testing.T) {
	// Lengths that are not powers of two exercise uneven gap chains.
	rng := rand.New(rand.NewSource(7))
	for _, n := range []int{3, 17, 100, 257, 1000} {
		in := make([]int, n)
		for i := range in {
			in[i] = rng.Intn(2_000_000_001) - 1_000_000_000
		}
		want := slices.Clone(in)
		slices.Sort(want)
		if got := ShellSort(in); !slices.Equal(got, want) {
			t.Fatalf("n=%d: not sorted", n)
		}
	}
}
