package sorting

import (
	"math/bits"
	"math/rand"
	"slices"
	"testing"
)

// algorithms lists every comparison sort plus CountingSort, so each test
// below runs against all of them.
var algorithms = map[string]func([]int) []int{
	"InsertionSort": InsertionSort[int],
	"MergeSort":     MergeSort[int],
	"QuickSort":     QuickSort[int],
	"HeapSort":      HeapSort[int],
	"CountingSort":  CountingSort,
}

func TestSortsTableDriven(t *testing.T) {
	cases := map[string][]int{
		"empty":          {},
		"single":         {7},
		"two reversed":   {2, 1},
		"already sorted": {1, 2, 3, 4, 5},
		"reverse sorted": {5, 4, 3, 2, 1},
		"duplicates":     {3, 1, 3, 2, 1, 3},
		"negatives":      {0, -5, 12, -1, 7, -5},
		"all equal":      {4, 4, 4, 4},
	}
	for algo, sortFn := range algorithms {
		for name, in := range cases {
			want := slices.Clone(in)
			slices.Sort(want)
			if got := sortFn(in); !slices.Equal(got, want) {
				t.Errorf("%s(%s) = %v, want %v", algo, name, got, want)
			}
		}
	}
}

func TestSortsNeverMutateInput(t *testing.T) {
	for algo, sortFn := range algorithms {
		in := []int{3, 1, 2}
		_ = sortFn(in)
		if !slices.Equal(in, []int{3, 1, 2}) {
			t.Errorf("%s mutated its input to %v", algo, in)
		}
	}
}

func TestSortsReturnNonNilForEmptyInput(t *testing.T) {
	for algo, sortFn := range algorithms {
		if got := sortFn(nil); got == nil {
			t.Errorf("%s(nil) returned nil, want empty slice", algo)
		}
	}
}

func TestSortsRandomAgainstStdlib(t *testing.T) {
	rng := rand.New(rand.NewSource(1))
	for trial := 0; trial < 200; trial++ {
		in := make([]int, rng.Intn(50))
		for i := range in {
			in[i] = rng.Intn(21) - 10 // small range forces many duplicates
		}
		want := slices.Clone(in)
		slices.Sort(want)
		for algo, sortFn := range algorithms {
			if got := sortFn(in); !slices.Equal(got, want) {
				t.Fatalf("%s(%v) = %v", algo, in, got)
			}
		}
	}
}

func TestGenericSortsWorkOnStrings(t *testing.T) {
	in := []string{"pear", "apple", "fig"}
	want := []string{"apple", "fig", "pear"}
	for name, got := range map[string][]string{
		"InsertionSort": InsertionSort(in), "MergeSort": MergeSort(in),
		"QuickSort": QuickSort(in), "HeapSort": HeapSort(in),
	} {
		if !slices.Equal(got, want) {
			t.Errorf("%s = %v", name, got)
		}
	}
}

// TestQuickSortRecursionDepthIsLogarithmic is a white-box check of the
// "recurse on the smaller side" rule.
func TestQuickSortRecursionDepthIsLogarithmic(t *testing.T) {
	const n = 1 << 14
	inputs := map[string][]int{"sorted": make([]int, n), "all equal": make([]int, n), "reversed": make([]int, n)}
	for i := 0; i < n; i++ {
		inputs["sorted"][i] = i
		inputs["reversed"][i] = n - i
	}
	limit := bits.Len(uint(n)) + 1 // log2(n) + 1 levels at most
	for name, a := range inputs {
		if depth := quickSort(a, 0, len(a)-1, 1); depth > limit {
			t.Errorf("%s: depth %d exceeds %d", name, depth, limit)
		}
		if !slices.IsSorted(a) {
			t.Errorf("%s: not sorted", name)
		}
	}
}

func TestMedianOfThree(t *testing.T) {
	for _, c := range []struct {
		a    []int
		want int
	}{
		{[]int{1, 2, 3}, 2}, {[]int{3, 2, 1}, 2}, {[]int{2, 3, 1}, 2},
		{[]int{1, 3, 2}, 2}, {[]int{5, 5, 1}, 5}, {[]int{9, 0, 0}, 0},
	} {
		if got := medianOfThree(c.a, 0, 2); got != c.want {
			t.Errorf("medianOfThree(%v) = %d, want %d", c.a, got, c.want)
		}
	}
}
