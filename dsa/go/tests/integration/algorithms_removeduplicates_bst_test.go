//go:build integration

// Integration tests: algorithms removeduplicates bst.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/mergesort"
	"tutorials/dsa/algorithms/twopointers/removeduplicates"
	"tutorials/dsa/datastructures/binarysearchtree"
)

// TestRemoveDuplicatesOfSortedEqualsBSTInOrder reaches "sorted distinct
// values" through two pipelines: sort then drop duplicates with two pointers,
// or insert into a BST and walk it in order.
func TestRemoveDuplicatesOfSortedEqualsBSTInOrder(t *testing.T) {
	for seed := int64(0); seed < 20; seed++ {
		values := randomInts(seed, 60, 30)
		tree := binarysearchtree.New()
		for _, v := range values {
			tree.Insert(v)
		}
		got := removeduplicates.RemoveDuplicates(mergesort.MergeSort(values))
		if !slices.Equal(got, tree.InOrder()) {
			t.Fatalf("seed %d: RemoveDuplicates(MergeSort) = %v, InOrder = %v", seed, got, tree.InOrder())
		}
	}
}
