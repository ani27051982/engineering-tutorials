// Package array implements a growable array (a "dynamic array" or "vector")
// on top of a fixed-size Go array allocation, so that the growth policy is
// visible instead of hidden inside the built-in append.
//
// Growth policy, shared by every language in the tutorials repo:
// capacity starts at 4, doubles when a write finds the array full, and never
// shrinks.
//
// Author: Animesh Kumar Dubey
package array

import (
	"errors"
	"fmt"
)

// InitialCapacity is the capacity of a freshly created DynamicArray.
const InitialCapacity = 4

// ErrIndexOutOfRange is returned (wrapped) when an index is outside the valid
// range of an operation. Test for it with errors.Is.
var ErrIndexOutOfRange = errors.New("index out of range")

// DynamicArray is a growable array of comparable values.
//
// Invariants:
//   - len(data) is the capacity; only data[:size] holds live elements.
//   - Slots in data[size:] always hold the zero value, so the garbage
//     collector can reclaim whatever they used to point to.
//
// The zero value is not ready to use; call New.
type DynamicArray[T comparable] struct {
	data []T
	size int
}

// New returns an empty DynamicArray with capacity InitialCapacity.
//
// Complexity: O(1).
func New[T comparable]() *DynamicArray[T] {
	return &DynamicArray[T]{data: make([]T, InitialCapacity)}
}

// growIfFull doubles the capacity when every slot is in use.
//
// Doubling (rather than adding a constant) is what makes Push amortised O(1):
// after a copy of n elements, the next n pushes are free, so the copy cost
// averages out to a constant per push.
func (a *DynamicArray[T]) growIfFull() {
	if a.size < len(a.data) {
		return
	}
	bigger := make([]T, 2*len(a.data))
	copy(bigger, a.data)
	a.data = bigger
}

// checkIndex reports whether 0 <= i < limit, as an error value.
func checkIndex(i, limit int) error {
	if i < 0 || i >= limit {
		return fmt.Errorf("%w: index %d, valid range [0, %d)", ErrIndexOutOfRange, i, limit)
	}
	return nil
}

// Push appends x at the end.
//
// Complexity: amortised O(1), O(n) when it has to grow.
func (a *DynamicArray[T]) Push(x T) {
	a.growIfFull()
	a.data[a.size] = x
	a.size++
}

// Get returns the element at index i.
//
// Complexity: O(1).
func (a *DynamicArray[T]) Get(i int) (T, error) {
	if err := checkIndex(i, a.size); err != nil {
		var zero T
		return zero, err
	}
	return a.data[i], nil
}

// Set replaces the element at index i with x.
//
// Complexity: O(1).
func (a *DynamicArray[T]) Set(i int, x T) error {
	if err := checkIndex(i, a.size); err != nil {
		return err
	}
	a.data[i] = x
	return nil
}

// Insert places x at index i and shifts later elements one slot right.
// i may equal Size(), which appends.
//
// The index is validated before growing, so a failed Insert never changes the
// capacity.
//
// Complexity: O(n - i) for the shift, plus O(n) when it has to grow.
func (a *DynamicArray[T]) Insert(i int, x T) error {
	if err := checkIndex(i, a.size+1); err != nil {
		return err
	}
	a.growIfFull()
	// copy handles overlapping ranges like memmove, so shifting right is safe.
	copy(a.data[i+1:a.size+1], a.data[i:a.size])
	a.data[i] = x
	a.size++
	return nil
}

// Remove deletes the element at index i, shifts later elements one slot
// left, and returns the removed element.
//
// Complexity: O(n - i).
func (a *DynamicArray[T]) Remove(i int) (T, error) {
	var zero T
	if err := checkIndex(i, a.size); err != nil {
		return zero, err
	}
	removed := a.data[i]
	copy(a.data[i:a.size-1], a.data[i+1:a.size])
	a.size--
	// Clear the vacated slot to keep the invariant (and avoid a memory leak
	// when T holds pointers).
	a.data[a.size] = zero
	return removed, nil
}

// IndexOf returns the index of the first element equal to x, or -1.
//
// Complexity: O(n).
func (a *DynamicArray[T]) IndexOf(x T) int {
	for i := 0; i < a.size; i++ {
		if a.data[i] == x {
			return i
		}
	}
	return -1
}

// Size returns the number of elements.
//
// Complexity: O(1).
func (a *DynamicArray[T]) Size() int { return a.size }

// Capacity returns how many elements fit before the next growth.
//
// Complexity: O(1).
func (a *DynamicArray[T]) Capacity() int { return len(a.data) }

// ToSlice returns a copy of the elements in order. The result is never nil,
// and changing it does not affect the array.
//
// Complexity: O(n).
func (a *DynamicArray[T]) ToSlice() []T {
	out := make([]T, a.size)
	copy(out, a.data[:a.size])
	return out
}
