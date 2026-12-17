//go:build integration

// Integration tests: datastructures bst mergesort.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/mergesort"
	"tutorials/dsa/datastructures/binarysearchtree"
)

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
	if got, want := tree.InOrder(), mergesort.MergeSort(distinct); !slices.Equal(got, want) {
		t.Fatalf("InOrder = %v\nMergeSort(distinct) = %v", got, want)
	}
}
