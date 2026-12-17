// Generic double-ended queue on a growable circular buffer, supporting
// constant-time pushes and pops at both ends and indexed access.
//
// Author: Animesh Kumar Dubey

package queue

import (
	"errors"
	"fmt"
)

// ErrIndexOutOfRange is returned by Deque.Get for i < 0 or i >= Size(). It
// is wrapped with the offending index, so compare with errors.Is.
var ErrIndexOutOfRange = errors.New("index out of range")

// Deque is a double-ended queue ("deck") on a circular buffer: elements can
// be added and removed at both the front and the back in O(1).
//
// It is the FIFO Queue's circular buffer with one more move: PushFront steps
// head BACKWARDS, wrapping from slot 0 to the last slot.
//
// Invariants:
//   - len(buf) is the capacity: InitialCapacity (4) times a power of two.
//     It doubles when a push finds the buffer full and never shrinks.
//   - 0 <= head < len(buf) and 0 <= count <= len(buf).
//   - Element i (0 = front) lives at buf[(head+i) % len(buf)]; the back is
//     element count-1.
//   - Every slot that holds no element holds the zero value.
//
// The zero value is not ready to use; call NewDeque.
type Deque[T any] struct {
	buf   []T
	head  int
	count int
}

// NewDeque returns an empty deque with capacity InitialCapacity (4).
func NewDeque[T any]() *Deque[T] {
	return &Deque[T]{buf: make([]T, InitialCapacity)}
}

// slot maps a logical index (0 = front) to its position in buf.
func (d *Deque[T]) slot(i int) int { return (d.head + i) % len(d.buf) }

// grow doubles the buffer and copies the elements in logical order into
// slots 0..count-1 ("unrolling" a wrapped buffer), so head becomes 0.
// Copying buf as-is would put the wrapped part (at the start of the old
// buffer) before the older elements.
func (d *Deque[T]) grow() {
	bigger := make([]T, 2*len(d.buf))
	for i := 0; i < d.count; i++ {
		bigger[i] = d.buf[d.slot(i)]
	}
	d.buf = bigger
	d.head = 0
}

// PushFront adds x before the front element.
//
// head moves one slot back with a FLOORED modulo: (0 - 1 + cap) % cap is
// cap-1. Go's % keeps the sign of the dividend, so the plain (head-1) % cap
// would give -1 and an index panic.
//
// Complexity: amortised O(1); O(n) when the buffer doubles.
func (d *Deque[T]) PushFront(x T) {
	if d.count == len(d.buf) {
		d.grow()
	}
	d.head = (d.head - 1 + len(d.buf)) % len(d.buf)
	d.buf[d.head] = x
	d.count++
}

// PushBack adds x after the back element.
//
// Complexity: amortised O(1); O(n) when the buffer doubles.
func (d *Deque[T]) PushBack(x T) {
	if d.count == len(d.buf) {
		d.grow()
	}
	d.buf[d.slot(d.count)] = x
	d.count++
}

// PopFront removes and returns the front element, or ErrEmpty.
//
// Complexity: O(1).
func (d *Deque[T]) PopFront() (T, error) {
	var zero T
	if d.count == 0 {
		return zero, ErrEmpty
	}
	x := d.buf[d.head]
	d.buf[d.head] = zero // keep the "empty slots hold zero" invariant
	d.head = (d.head + 1) % len(d.buf)
	d.count--
	return x, nil
}

// PopBack removes and returns the back element, or ErrEmpty. The back lives
// at (head + count - 1) % cap, not at count - 1: once head has moved, the
// two differ.
//
// Complexity: O(1).
func (d *Deque[T]) PopBack() (T, error) {
	var zero T
	if d.count == 0 {
		return zero, ErrEmpty
	}
	i := d.slot(d.count - 1)
	x := d.buf[i]
	d.buf[i] = zero
	d.count--
	return x, nil
}

// PeekFront returns the front element without removing it, or ErrEmpty.
//
// Complexity: O(1).
func (d *Deque[T]) PeekFront() (T, error) {
	if d.count == 0 {
		var zero T
		return zero, ErrEmpty
	}
	return d.buf[d.head], nil
}

// PeekBack returns the back element without removing it, or ErrEmpty.
//
// Complexity: O(1).
func (d *Deque[T]) PeekBack() (T, error) {
	if d.count == 0 {
		var zero T
		return zero, ErrEmpty
	}
	return d.buf[d.slot(d.count-1)], nil
}

// Get returns the i-th element counted from the front, or
// ErrIndexOutOfRange when i < 0 or i >= Size(). Random access is what a
// circular buffer gives over a linked deque.
//
// Complexity: O(1).
func (d *Deque[T]) Get(i int) (T, error) {
	if i < 0 || i >= d.count {
		var zero T
		return zero, fmt.Errorf("%w: index %d, size %d", ErrIndexOutOfRange, i, d.count)
	}
	return d.buf[d.slot(i)], nil
}

// Size returns the number of elements.
//
// Complexity: O(1).
func (d *Deque[T]) Size() int { return d.count }

// IsEmpty reports whether the deque has no elements.
//
// Complexity: O(1).
func (d *Deque[T]) IsEmpty() bool { return d.count == 0 }

// Capacity returns the length of the circular buffer.
//
// Complexity: O(1).
func (d *Deque[T]) Capacity() int { return len(d.buf) }

// ToSlice returns the elements from front to back (never nil).
//
// Complexity: O(n).
func (d *Deque[T]) ToSlice() []T {
	out := make([]T, d.count)
	for i := range out {
		out[i] = d.buf[d.slot(i)]
	}
	return out
}
