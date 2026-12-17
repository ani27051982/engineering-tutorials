// Unit tests for tim_sort.go in the timsort package.
//
// Author: Animesh Kumar Dubey

package timsort

import (
	"cmp"
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestContract(t *testing.T) { sortcheck.Contract(t, TimSort[int]) }

func TestWorksOnStrings(t *testing.T) { sortcheck.Strings(t, TimSort[string]) }

func TestLongInputsExerciseMerges(t *testing.T) {
	// Inputs longer than MinRun need real merges; mixed shapes produce runs
	// of different lengths and so exercise every branch of mergeCollapse.
	rng := rand.New(rand.NewSource(11))
	shapes := map[string]func(n int) []int{
		"random": func(n int) []int {
			xs := make([]int, n)
			for i := range xs {
				xs[i] = rng.Intn(100)
			}
			return xs
		},
		"ascending blocks": func(n int) []int {
			xs := make([]int, n)
			for i := range xs {
				xs[i] = i % 45
			}
			return xs
		},
		"descending": func(n int) []int {
			xs := make([]int, n)
			for i := range xs {
				xs[i] = n - i
			}
			return xs
		},
		"organ pipe": func(n int) []int {
			xs := make([]int, n)
			for i := range xs {
				xs[i] = min(i, n-i)
			}
			return xs
		},
	}
	for name, gen := range shapes {
		for _, n := range []int{31, 32, 33, 64, 65, 100, 500, 2000} {
			in := gen(n)
			want := slices.Clone(in)
			slices.Sort(want)
			if got := TimSort(in); !slices.Equal(got, want) {
				t.Fatalf("%s n=%d: not sorted", name, n)
			}
		}
	}
}

type rec struct {
	key int
	tag int // original position
}

func byKey(a, b rec) int { return cmp.Compare(a.key, b.key) }

func TestFuncIsStableOnLongInputs(t *testing.T) {
	rng := rand.New(rand.NewSource(5))
	for _, n := range []int{10, 70, 300, 1500} {
		in := make([]rec, n)
		for i := range in {
			in[i] = rec{key: rng.Intn(8), tag: i}
		}
		want := slices.Clone(in)
		slices.SortStableFunc(want, byKey)
		if got := TimSortFunc(in, byKey); !slices.Equal(got, want) {
			t.Fatalf("n=%d: not the stable order", n)
		}
	}
}

func TestNonStrictDescendingRunIsNotReversed(t *testing.T) {
	// 5a 5b 4 3: the descending run must stop before the equal pair.
	in := []rec{{5, 0}, {5, 1}, {4, 2}, {3, 3}}
	want := []rec{{3, 3}, {4, 2}, {5, 0}, {5, 1}}
	if got := TimSortFunc(in, byKey); !slices.Equal(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
}

func TestNaturalRunDetection(t *testing.T) {
	s := &sorter[int]{a: []int{9, 7, 3, 3, 8}, less: func(x, y int) bool { return x < y }}
	if hi := s.naturalRunEnd(0); hi != 3 || !slices.Equal(s.a[:3], []int{3, 7, 9}) {
		t.Fatalf("strictly descending run: hi=%d a=%v", hi, s.a)
	}
	s = &sorter[int]{a: []int{1, 2, 2, 5, 0}, less: func(x, y int) bool { return x < y }}
	if hi := s.naturalRunEnd(0); hi != 4 {
		t.Fatalf("non-descending run: hi=%d", hi)
	}
}

func TestRunStackStaysShallow(t *testing.T) {
	// The invariants keep the stack height O(log n). Check after each push on
	// an input whose runs all have length MinRun.
	n := 64 * MinRun
	xs := make([]int, n)
	for i := range xs {
		xs[i] = (i / MinRun) % 2 * (n - i) // alternating flat and descending blocks
	}
	s := &sorter[int]{a: xs, less: func(x, y int) bool { return x < y }}
	maxDepth := 0
	for lo := 0; lo < n; {
		hi := s.naturalRunEnd(lo)
		if forced := min(lo+MinRun, n); hi < forced {
			s.binaryInsertion(lo, forced, hi)
			hi = forced
		}
		s.runs = append(s.runs, run{lo, hi - lo})
		s.mergeCollapse()
		maxDepth = max(maxDepth, len(s.runs))
		lo = hi
	}
	if maxDepth > 10 {
		t.Fatalf("run stack reached depth %d for %d runs", maxDepth, n/MinRun)
	}
}
