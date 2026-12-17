//go:build regression

// Regression tests: datastructures heap bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"slices"
	"testing"

	"tutorials/dsa/datastructures/heap"
)

// Named bug regressions for the heaps and the priority queue.

// Bug (heap_pop_last_element): popping the only element moved the last
// element (itself) to the root and sifted it, leaving a stale root behind.
func TestDSHeapPopLastElement(t *testing.T) {
	h := heap.NewMin[int]()
	h.Push(5)
	if v, err := h.Pop(); v != 5 || err != nil {
		t.Fatalf("Pop = %d, %v", v, err)
	}
	if !h.IsEmpty() {
		t.Fatalf("heap not empty after popping its only element: size %d", h.Size())
	}
	if _, err := h.Peek(); !errors.Is(err, heap.ErrEmpty) {
		t.Fatalf("Peek on the emptied heap: %v", err)
	}
	h.Push(3)
	if v, _ := h.Pop(); v != 3 {
		t.Fatalf("Pop after re-push = %d, want 3", v)
	}
}

// Bug (heap_sift_down_picks_smaller_child): sift-down swapped with the
// LEFT child (or the wrong one) instead of the one that must come out
// first, breaking the heap property under the new parent.
func TestDSHeapSiftDownPicksSmallerChild(t *testing.T) {
	minHeap := heap.NewMin[int]()
	minHeap.Heapify([]int{9, 5, 1, 7, 6, 2, 3}) // right child 1 is the smaller one
	if got := minHeap.Drain(); !slices.Equal(got, []int{1, 2, 3, 5, 6, 7, 9}) {
		t.Fatalf("min-heap drain = %v", got)
	}
	maxHeap := heap.NewMax[int]()
	maxHeap.Heapify([]int{1, 5, 9, 3, 4, 8, 7}) // larger for the max-heap
	if got := maxHeap.Drain(); !slices.Equal(got, []int{9, 8, 7, 5, 4, 3, 1}) {
		t.Fatalf("max-heap drain = %v", got)
	}
}

// Bug (priority_queue_equal_priorities_are_fifo): ordering by priority alone
// lets the heap's swaps scramble equal priorities.
func TestDSPriorityQueueEqualPrioritiesAreFIFO(t *testing.T) {
	q := heap.NewPriorityQueue[int]()
	for i := 0; i < 10; i++ {
		q.Push(5, i)
	}
	q.Push(1, 100)
	if first, _ := q.Pop(); first.Value != 100 {
		t.Fatalf("first Pop = %+v, want value 100", first)
	}
	for want := 0; want < 10; want++ {
		if it, err := q.Pop(); err != nil || it.Value != want || it.Priority != 5 {
			t.Fatalf("Pop = %+v, %v; want {5 %d}", it, err, want)
		}
	}
}
