// Package queue implements a first-in, first-out (FIFO) queue as a circular
// buffer: a fixed-size slice, the index of the front element (head) and a
// count of live elements.
//
// Why not just `items = items[1:]`? Re-slicing from the front never reuses
// the freed slots at the start of the backing array, so a long-lived queue
// keeps reallocating. A circular buffer wraps the write position around to
// the start and reuses every slot.
//
// Author: Animesh Kumar Dubey
package queue

import "errors"

// InitialCapacity is the size of the buffer allocated for a new queue.
const InitialCapacity = 4

// ErrEmpty is returned by Dequeue and Peek on an empty queue.
var ErrEmpty = errors.New("queue is empty")

// Queue is a FIFO queue backed by a circular buffer.
//
// Invariants:
//   - 0 <= head < len(buf) and 0 <= count <= len(buf).
//   - The live elements, front to back, are buf[(head+i) % len(buf)] for
//     i in [0, count). They may wrap past the end of buf.
//   - Every other slot holds the zero value.
//
// The zero value is not ready to use; call New.
type Queue[T any] struct {
	buf   []T
	head  int
	count int
}

// New returns an empty queue with capacity InitialCapacity.
func New[T any]() *Queue[T] {
	return &Queue[T]{buf: make([]T, InitialCapacity)}
}

// grow doubles the buffer and "unrolls" the wrapped contents so the front
// element lands at index 0 of the new buffer.
//
// Copying buf as-is would be a bug: when the elements wrap (head > 0), the
// segment at the start of the old buffer belongs AFTER the segment at the
// end, and a straight copy would put it first.
func (q *Queue[T]) grow() {
	bigger := make([]T, 2*len(q.buf))
	n := copy(bigger, q.buf[q.head:]) // from head to the physical end
	copy(bigger[n:], q.buf[:q.head])  // the wrapped part, if any
	q.buf = bigger
	q.head = 0
}

// Enqueue adds x at the back of the queue.
//
// Complexity: amortised O(1); O(n) when the buffer doubles.
func (q *Queue[T]) Enqueue(x T) {
	if q.count == len(q.buf) {
		q.grow()
	}
	tail := (q.head + q.count) % len(q.buf)
	q.buf[tail] = x
	q.count++
}

// Dequeue removes and returns the front element, or ErrEmpty.
//
// Complexity: O(1).
func (q *Queue[T]) Dequeue() (T, error) {
	var zero T
	if q.count == 0 {
		return zero, ErrEmpty
	}
	front := q.buf[q.head]
	q.buf[q.head] = zero // keep the "other slots are zero" invariant
	q.head = (q.head + 1) % len(q.buf)
	q.count--
	return front, nil
}

// Peek returns the front element without removing it, or ErrEmpty.
//
// Complexity: O(1).
func (q *Queue[T]) Peek() (T, error) {
	if q.count == 0 {
		var zero T
		return zero, ErrEmpty
	}
	return q.buf[q.head], nil
}

// Size returns the number of elements.
//
// Complexity: O(1).
func (q *Queue[T]) Size() int { return q.count }

// IsEmpty reports whether the queue has no elements.
//
// Complexity: O(1).
func (q *Queue[T]) IsEmpty() bool { return q.count == 0 }
