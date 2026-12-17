// Generic MinHeap and MaxHeap wrappers over a shared binary heap, with push,
// pop, peek, bottom-up heapify and drain.
//
// Author: Animesh Kumar Dubey

package heap

import "cmp"

// MinHeap is a binary heap that pops its SMALLEST element first.
//
// The zero value is not ready to use; call NewMin.
type MinHeap[T cmp.Ordered] struct{ h binaryHeap[T] }

// NewMin returns an empty min-heap.
func NewMin[T cmp.Ordered]() *MinHeap[T] {
	return &MinHeap[T]{binaryHeap[T]{before: func(a, b T) bool { return a < b }}}
}

// Push adds x.
//
// Complexity: O(log n) (amortised: the slice occasionally grows).
func (m *MinHeap[T]) Push(x T) { m.h.push(x) }

// Pop removes and returns the smallest element, or ErrEmpty.
//
// Complexity: O(log n).
func (m *MinHeap[T]) Pop() (T, error) { return m.h.pop() }

// Peek returns the smallest element without removing it, or ErrEmpty.
//
// Complexity: O(1).
func (m *MinHeap[T]) Peek() (T, error) { return m.h.peek() }

// Heapify REPLACES the contents with the elements of xs (which is copied,
// not kept), building the heap bottom-up.
//
// Complexity: O(n).
func (m *MinHeap[T]) Heapify(xs []T) { m.h.heapify(xs) }

// Drain pops every element and returns them in pop order (ascending); the
// heap is empty afterwards. Heapify followed by Drain is heap sort.
//
// Complexity: O(n log n).
func (m *MinHeap[T]) Drain() []T { return m.h.drain() }

// Size returns the number of elements.
//
// Complexity: O(1).
func (m *MinHeap[T]) Size() int { return len(m.h.items) }

// IsEmpty reports whether the heap has no elements.
//
// Complexity: O(1).
func (m *MinHeap[T]) IsEmpty() bool { return len(m.h.items) == 0 }

// MaxHeap is a binary heap that pops its LARGEST element first. It is the
// min-heap with the comparison reversed.
//
// The zero value is not ready to use; call NewMax.
type MaxHeap[T cmp.Ordered] struct{ h binaryHeap[T] }

// NewMax returns an empty max-heap.
func NewMax[T cmp.Ordered]() *MaxHeap[T] {
	return &MaxHeap[T]{binaryHeap[T]{before: func(a, b T) bool { return a > b }}}
}

// Push adds x.
//
// Complexity: O(log n).
func (m *MaxHeap[T]) Push(x T) { m.h.push(x) }

// Pop removes and returns the largest element, or ErrEmpty.
//
// Complexity: O(log n).
func (m *MaxHeap[T]) Pop() (T, error) { return m.h.pop() }

// Peek returns the largest element without removing it, or ErrEmpty.
//
// Complexity: O(1).
func (m *MaxHeap[T]) Peek() (T, error) { return m.h.peek() }

// Heapify REPLACES the contents with the elements of xs (copied), building
// the heap bottom-up.
//
// Complexity: O(n).
func (m *MaxHeap[T]) Heapify(xs []T) { m.h.heapify(xs) }

// Drain pops every element and returns them in pop order (descending); the
// heap is empty afterwards.
//
// Complexity: O(n log n).
func (m *MaxHeap[T]) Drain() []T { return m.h.drain() }

// Size returns the number of elements.
//
// Complexity: O(1).
func (m *MaxHeap[T]) Size() int { return len(m.h.items) }

// IsEmpty reports whether the heap has no elements.
//
// Complexity: O(1).
func (m *MaxHeap[T]) IsEmpty() bool { return len(m.h.items) == 0 }
