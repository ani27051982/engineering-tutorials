//go:build integration

// Integration tests: datastructures linkedlist array mergesort.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/mergesort"
	"tutorials/dsa/datastructures/array"
	"tutorials/dsa/datastructures/linkedlist"
)

// TestLinkedListToArrayToMergeSortRoundTrip moves values through three
// topics: linked list -> dynamic array -> merge sort -> back into a list.
func TestLinkedListToArrayToMergeSortRoundTrip(t *testing.T) {
	values := []int{42, -7, 19, 0, 19, 3, -50, 8}

	list := linkedlist.New[int]()
	for _, v := range values {
		list.PushBack(v)
	}

	arr := array.New[int]()
	for _, v := range list.ToSlice() {
		arr.Push(v)
	}
	if arr.Size() != list.Size() || arr.Capacity() != 8 {
		t.Fatalf("array size %d capacity %d", arr.Size(), arr.Capacity())
	}

	sorted := mergesort.MergeSort(arr.ToSlice())

	back := linkedlist.New[int]()
	for _, v := range sorted {
		back.PushBack(v)
	}
	want := slices.Clone(values)
	slices.Sort(want)
	if !slices.Equal(back.ToSlice(), want) {
		t.Fatalf("round trip = %v, want %v", back.ToSlice(), want)
	}
	// The original list and array are untouched by sorting.
	if !slices.Equal(list.ToSlice(), values) || !slices.Equal(arr.ToSlice(), values) {
		t.Fatal("sorting modified its source containers")
	}
}
