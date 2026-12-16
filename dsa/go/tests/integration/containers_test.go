//go:build integration

package integration

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting"
	"tutorials/dsa/datastructures/array"
	"tutorials/dsa/datastructures/linkedlist"
	"tutorials/dsa/datastructures/queue"
	"tutorials/dsa/datastructures/stack"
)

// TestReverseQueueWithStack drains a queue into a stack and back: FIFO in,
// LIFO out, so the queue ends up reversed. Enough elements are used to make
// both containers grow, and the queue is wrapped first.
func TestReverseQueueWithStack(t *testing.T) {
	q := queue.New[int]()
	for i := 0; i < 3; i++ {
		q.Enqueue(-1) // filler that is dequeued, so head moves and later writes wrap
	}
	for i := 0; i < 3; i++ {
		_, _ = q.Dequeue()
	}
	for i := 1; i <= 10; i++ {
		q.Enqueue(i)
	}

	s := stack.New[int]()
	for !q.IsEmpty() {
		x, err := q.Dequeue()
		if err != nil {
			t.Fatal(err)
		}
		s.Push(x)
	}
	for !s.IsEmpty() {
		x, _ := s.Pop()
		q.Enqueue(x)
	}

	var got []int
	for !q.IsEmpty() {
		x, _ := q.Dequeue()
		got = append(got, x)
	}
	if want := []int{10, 9, 8, 7, 6, 5, 4, 3, 2, 1}; !slices.Equal(got, want) {
		t.Fatalf("reversed queue = %v, want %v", got, want)
	}
}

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

	sorted := sorting.MergeSort(arr.ToSlice())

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
