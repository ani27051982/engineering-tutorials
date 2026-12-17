// Package stack implements a last-in, first-out (LIFO) stack backed by a Go
// slice.
//
// The top of the stack is the END of the slice: appending and truncating at
// the end are O(1), while working at the front would shift every element.
//
// Author: Animesh Kumar Dubey
package stack

import "errors"

// ErrEmpty is returned by Pop and Peek on an empty stack.
var ErrEmpty = errors.New("stack is empty")

// Stack is a LIFO container. items[len(items)-1] is the top.
//
// The zero value is an empty stack ready to use.
type Stack[T any] struct {
	items []T
}

// New returns an empty stack. It is equivalent to &Stack[T]{}.
func New[T any]() *Stack[T] { return &Stack[T]{} }

// Push puts x on top of the stack.
//
// Complexity: amortised O(1) (append may reallocate).
func (s *Stack[T]) Push(x T) {
	s.items = append(s.items, x)
}

// Pop removes and returns the top element, or ErrEmpty.
//
// Complexity: O(1).
func (s *Stack[T]) Pop() (T, error) {
	var zero T
	if len(s.items) == 0 {
		return zero, ErrEmpty
	}
	last := len(s.items) - 1
	top := s.items[last]
	// Clear the slot before shrinking the length: the backing array still
	// holds it, and a stale pointer there would keep garbage alive.
	s.items[last] = zero
	s.items = s.items[:last]
	return top, nil
}

// Peek returns the top element without removing it, or ErrEmpty.
//
// Complexity: O(1).
func (s *Stack[T]) Peek() (T, error) {
	if len(s.items) == 0 {
		var zero T
		return zero, ErrEmpty
	}
	return s.items[len(s.items)-1], nil
}

// Size returns the number of elements.
//
// Complexity: O(1).
func (s *Stack[T]) Size() int { return len(s.items) }

// IsEmpty reports whether the stack has no elements.
//
// Complexity: O(1).
func (s *Stack[T]) IsEmpty() bool { return len(s.items) == 0 }
