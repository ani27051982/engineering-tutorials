// Package heap implements array-backed binary heaps:
//
//   - MinHeap and MaxHeap over any ordered type (min_heap.go);
//   - PriorityQueue, a min-priority queue of (priority, value) pairs that is
//     FIFO among equal priorities (priority_queue.go).
//
// All three share one engine, binaryHeap, parameterised by a "comes out
// first" function. A binary heap is a complete binary tree stored level by
// level in a slice: the children of index i are 2i+1 and 2i+2 and its parent
// is (i-1)/2, so no pointers are needed. The heap property says every node
// comes out no later than its children, which puts the next element to pop
// at index 0.
//
// Go's standard library offers container/heap, an interface-based version of
// the same algorithm; this package spells the sifts out.
//
// Author: Animesh Kumar Dubey
package heap

import "errors"

// ErrEmpty is returned by Pop and Peek on an empty heap or queue.
var ErrEmpty = errors.New("heap is empty")

// binaryHeap is the shared engine. before(a, b) reports whether a must come
// out before b (a < b for a min-heap).
//
// Invariant (heap property): for every i > 0,
// !before(items[i], items[(i-1)/2]): no child comes out before its parent.
type binaryHeap[T any] struct {
	items  []T
	before func(a, b T) bool
}

// siftUp moves items[i] up while it must come out before its parent.
//
// Complexity: O(log n), the height of the tree.
func (h *binaryHeap[T]) siftUp(i int) {
	for i > 0 {
		parent := (i - 1) / 2
		if !h.before(h.items[i], h.items[parent]) {
			return
		}
		h.items[i], h.items[parent] = h.items[parent], h.items[i]
		i = parent
	}
}

// siftDown moves items[i] down while a child must come out before it. It
// swaps with the child that comes out FIRST (the smaller child of a
// min-heap): swapping with the other one would put that child above its
// sibling and break the heap property.
//
// Complexity: O(log n).
func (h *binaryHeap[T]) siftDown(i int) {
	n := len(h.items)
	for {
		best, left, right := i, 2*i+1, 2*i+2
		if left < n && h.before(h.items[left], h.items[best]) {
			best = left
		}
		if right < n && h.before(h.items[right], h.items[best]) {
			best = right
		}
		if best == i {
			return
		}
		h.items[i], h.items[best] = h.items[best], h.items[i]
		i = best
	}
}

func (h *binaryHeap[T]) push(x T) {
	h.items = append(h.items, x)
	h.siftUp(len(h.items) - 1)
}

// pop removes the root: the last element moves to the root and sifts down.
// When the root WAS the last element there is nothing left to sift; sifting
// anyway would resurrect the stale root.
func (h *binaryHeap[T]) pop() (T, error) {
	var zero T
	if len(h.items) == 0 {
		return zero, ErrEmpty
	}
	top := h.items[0]
	last := len(h.items) - 1
	h.items[0] = h.items[last]
	h.items[last] = zero // drop the reference for the garbage collector
	h.items = h.items[:last]
	if last > 0 {
		h.siftDown(0)
	}
	return top, nil
}

func (h *binaryHeap[T]) peek() (T, error) {
	if len(h.items) == 0 {
		var zero T
		return zero, ErrEmpty
	}
	return h.items[0], nil
}

// heapify replaces the contents with a copy of xs and restores the heap
// property bottom-up: sift down every internal node, from the last one
// (index n/2-1) to the root. Most nodes are near the bottom and sift only a
// little, which is why this is O(n) and not O(n log n) like n pushes.
func (h *binaryHeap[T]) heapify(xs []T) {
	h.items = append(make([]T, 0, len(xs)), xs...)
	for i := len(h.items)/2 - 1; i >= 0; i-- {
		h.siftDown(i)
	}
}

func (h *binaryHeap[T]) drain() []T {
	out := make([]T, 0, len(h.items))
	for len(h.items) > 0 {
		x, _ := h.pop()
		out = append(out, x)
	}
	return out
}
