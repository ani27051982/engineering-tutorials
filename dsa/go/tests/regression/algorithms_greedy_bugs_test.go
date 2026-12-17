//go:build regression

// Regression tests: algorithms greedy bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"math"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/greedy/activityselection"
	"tutorials/dsa/algorithms/greedy/fractionalknapsack"
	"tutorials/dsa/algorithms/greedy/huffmancoding"
	"tutorials/dsa/algorithms/greedy/jobsequencing"
)

// Named bug regressions for the greedy lessons.

// Bug: a strict > makes touching activities incompatible.
func TestMoreActivitySelectionAllowsTouchingActivities(t *testing.T) {
	got, err := activityselection.ActivitySelection([][2]int{{1, 3}, {3, 5}, {5, 7}})
	if err != nil || !slices.Equal(got, []int{0, 1, 2}) {
		t.Errorf("got %v, %v; want [0 1 2]", got, err)
	}
}

// Bug: returning positions in the sorted order instead of original indices,
// or sorting by start time.
func TestMoreActivitySelectionReturnsOriginalIndicesByFinishTime(t *testing.T) {
	got, err := activityselection.ActivitySelection([][2]int{{0, 10}, {1, 2}, {3, 4}})
	if err != nil || !slices.Equal(got, []int{1, 2}) {
		t.Errorf("got %v, %v; want [1 2]", got, err)
	}
}

// Bug: integer division when taking a fraction of an item.
func TestMoreFractionalKnapsackDoesNotTruncateFractions(t *testing.T) {
	got, err := fractionalknapsack.FractionalKnapsack([]int{3}, []int{10}, 1)
	if err != nil || math.Abs(got-10.0/3) > 1e-9 {
		t.Errorf("got %v, %v; want 3.333...", got, err)
	}
}

// Bug: sorting by value (or weight) instead of by value/weight ratio.
func TestMoreFractionalKnapsackSortsByRatio(t *testing.T) {
	// Item 0 is the most valuable but the least dense.
	got, err := fractionalknapsack.FractionalKnapsack([]int{10, 1, 1}, []int{20, 5, 5}, 2)
	if err != nil || math.Abs(got-10) > 1e-9 {
		t.Errorf("got %v, %v; want 10", got, err)
	}
}

// Bug: a heap ordered by frequency only breaks the tie between the leaf c(2)
// and the merged node ab(2) however the library likes.
func TestMoreHuffmanLeafBeatsLaterMergedNodeOnTies(t *testing.T) {
	got, err := huffmancoding.HuffmanCodes([]huffmancoding.Frequency{{Symbol: "a", Count: 1}, {Symbol: "b", Count: 1}, {Symbol: "c", Count: 2}})
	want := []huffmancoding.Code{{Symbol: "a", Bits: "10"}, {Symbol: "b", Bits: "11"}, {Symbol: "c", Bits: "0"}}
	if err != nil || !slices.Equal(got, want) {
		t.Errorf("got %v, %v; want %v", got, err, want)
	}
}

// Bug: a single symbol ends up at the root with an empty code.
func TestMoreHuffmanSingleSymbolGetsCodeZero(t *testing.T) {
	got, err := huffmancoding.HuffmanCodes([]huffmancoding.Frequency{{Symbol: "x", Count: 5}})
	if err != nil || len(got) != 1 || got[0].Bits != "0" {
		t.Errorf("got %v, %v; want [{x 0}]", got, err)
	}
}

// Bug: putting each job in the EARLIEST free slot blocks tighter deadlines.
func TestMoreJobSequencingUsesTheLatestFreeSlot(t *testing.T) {
	got, err := jobsequencing.JobSequencing([]jobsequencing.Job{{ID: "a", Deadline: 2, Profit: 50}, {ID: "b", Deadline: 1, Profit: 40}})
	if err != nil || got.Profit != 90 || !slices.Equal(got.Schedule, []string{"b", "a"}) {
		t.Errorf("got %+v, %v; want profit 90, schedule [b a]", got, err)
	}
}
