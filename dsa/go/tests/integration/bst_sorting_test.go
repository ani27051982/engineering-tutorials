//go:build integration

package integration

import (
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting"
	"tutorials/dsa/algorithms/twopointers"
	"tutorials/dsa/datastructures/binarysearchtree"
)

// randomInts returns n values in [0, span) from a seeded generator, so a
// failure is reproducible.
func randomInts(seed int64, n, span int) []int {
	rng := rand.New(rand.NewSource(seed))
	out := make([]int, n)
	for i := range out {
		out[i] = rng.Intn(span)
	}
	return out
}

// TestBSTInOrderEqualsMergeSortOfDistinctValues: a BST rejects duplicates and
// its in-order walk is ascending, so it must equal the sorted distinct inputs.
func TestBSTInOrderEqualsMergeSortOfDistinctValues(t *testing.T) {
	values := randomInts(11, 200, 120)
	tree := binarysearchtree.New()
	seen := map[int]bool{}
	var distinct []int
	for _, v := range values {
		if tree.Insert(v) != !seen[v] {
			t.Fatalf("Insert(%d) disagreed with the set of seen values", v)
		}
		if !seen[v] {
			seen[v] = true
			distinct = append(distinct, v)
		}
	}
	if got, want := tree.InOrder(), sorting.MergeSort(distinct); !slices.Equal(got, want) {
		t.Fatalf("InOrder = %v\nMergeSort(distinct) = %v", got, want)
	}
}

// TestRemoveDuplicatesOfSortedEqualsBSTInOrder runs the same idea through a
// different pipeline: sort first, then drop duplicates with two pointers.
func TestRemoveDuplicatesOfSortedEqualsBSTInOrder(t *testing.T) {
	for seed := int64(0); seed < 20; seed++ {
		values := randomInts(seed, 60, 30)
		tree := binarysearchtree.New()
		for _, v := range values {
			tree.Insert(v)
		}
		got := twopointers.RemoveDuplicates(sorting.MergeSort(values))
		if !slices.Equal(got, tree.InOrder()) {
			t.Fatalf("seed %d: RemoveDuplicates(MergeSort) = %v, InOrder = %v", seed, got, tree.InOrder())
		}
	}
}
