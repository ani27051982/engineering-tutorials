// Generic circular singly linked list that keeps only a tail pointer, with
// rotation, cycling, search, removal and a Josephus elimination.
//
// Author: Animesh Kumar Dubey

package linkedlist

import (
	"errors"
	"fmt"
)

// ErrInvalidArgument is returned by CircularLinkedList.Rotate (k < 0),
// Cycle (n < 0) and Josephus (k < 1). It is wrapped with the bad value, so
// compare with errors.Is.
var ErrInvalidArgument = errors.New("invalid argument")

// cnode is one link of a circular list. next is never nil while the node is
// in a list: the last node points back to the first.
type cnode[T any] struct {
	value T
	next  *cnode[T]
}

// CircularLinkedList is a singly linked list whose last node points back to
// the first, so the nodes form a ring. It keeps ONLY a pointer to the last
// node (tail) and a size counter: tail.next is the head, so both ends are
// reachable in O(1) with a single pointer.
//
// Invariants (checked by the unit tests):
//   - size == 0  <=>  tail == nil
//   - walking next from tail.next (the head) returns to tail.next after
//     exactly size steps, passing tail on the last step
//   - a one-element list has tail.next == tail (the node points to itself)
//
// The zero value is an empty list ready to use.
type CircularLinkedList[T comparable] struct {
	tail *cnode[T]
	size int
}

// NewCircular returns an empty circular linked list.
func NewCircular[T comparable]() *CircularLinkedList[T] { return &CircularLinkedList[T]{} }

// PushFront inserts x before the head: the new node goes between tail and
// the old head.
//
// Complexity: O(1).
func (l *CircularLinkedList[T]) PushFront(x T) {
	n := &cnode[T]{value: x}
	if l.tail == nil {
		n.next = n // a single node is a ring of one
		l.tail = n
	} else {
		n.next = l.tail.next
		l.tail.next = n
	}
	l.size++
}

// PushBack appends x after the tail. In a ring "before the head" and "after
// the tail" are the same place, so it is PushFront followed by moving the
// tail forward onto the new node.
//
// Complexity: O(1).
func (l *CircularLinkedList[T]) PushBack(x T) {
	l.PushFront(x)
	l.tail = l.tail.next
}

// PopFront removes and returns the head, or ErrEmpty. Popping the only node
// sets tail to nil (the node points to itself, so "tail.next = head.next"
// would keep it alive).
//
// Complexity: O(1).
func (l *CircularLinkedList[T]) PopFront() (T, error) {
	if l.tail == nil {
		var zero T
		return zero, ErrEmpty
	}
	return l.removeAfter(l.tail), nil
}

// PeekFront returns the head's value, or ErrEmpty.
//
// Complexity: O(1).
func (l *CircularLinkedList[T]) PeekFront() (T, error) {
	if l.tail == nil {
		var zero T
		return zero, ErrEmpty
	}
	return l.tail.next.value, nil
}

// PeekBack returns the tail's value, or ErrEmpty.
//
// Complexity: O(1).
func (l *CircularLinkedList[T]) PeekBack() (T, error) {
	if l.tail == nil {
		var zero T
		return zero, ErrEmpty
	}
	return l.tail.value, nil
}

// removeAfter unlinks prev.next and returns its value. In a singly linked
// ring we always remove "the node after prev", because that is the only
// node whose predecessor we know.
//
// If the victim is the tail, prev becomes the new tail; forgetting this
// leaves tail pointing at a detached node, and the next PushBack or PeekBack
// uses it.
func (l *CircularLinkedList[T]) removeAfter(prev *cnode[T]) T {
	victim := prev.next
	if victim == prev { // the last remaining node
		l.tail = nil
	} else {
		prev.next = victim.next
		if victim == l.tail {
			l.tail = prev
		}
	}
	victim.next = nil
	l.size--
	return victim.value
}

// Rotate moves the head forward k steps: [1 2 3 4 5] rotated by 2 is
// [3 4 5 1 2]. Only the tail pointer moves, and only k mod Size() steps, so
// Rotate(13) on five elements costs as much as Rotate(3). It is a no-op on
// an empty list. ErrInvalidArgument for k < 0 (checked even when empty).
//
// Complexity: O(k mod n).
func (l *CircularLinkedList[T]) Rotate(k int) error {
	if k < 0 {
		return fmt.Errorf("%w: rotate by %d, want k >= 0", ErrInvalidArgument, k)
	}
	if l.tail == nil {
		return nil
	}
	for steps := k % l.size; steps > 0; steps-- {
		l.tail = l.tail.next
	}
	return nil
}

// Cycle returns the first n values met when walking next from the head,
// wrapping around as often as needed: [1 2 3] with n = 7 gives
// [1 2 3 1 2 3 1]. An empty list gives an empty slice.
// ErrInvalidArgument for n < 0.
//
// Complexity: O(n).
func (l *CircularLinkedList[T]) Cycle(n int) ([]T, error) {
	if n < 0 {
		return nil, fmt.Errorf("%w: cycle length %d, want n >= 0", ErrInvalidArgument, n)
	}
	out := make([]T, 0, n)
	if l.tail == nil {
		return out, nil
	}
	for node, i := l.tail.next, 0; i < n; i++ {
		out = append(out, node.value)
		node = node.next
	}
	return out, nil
}

// Find returns the index (counting from the head) of the first element equal
// to x, or -1. The loop counts steps instead of waiting for nil: a ring has
// no nil to stop at.
//
// Complexity: O(n).
func (l *CircularLinkedList[T]) Find(x T) int {
	if l.tail == nil {
		return -1
	}
	node := l.tail.next
	for i := 0; i < l.size; i++ {
		if node.value == x {
			return i
		}
		node = node.next
	}
	return -1
}

// Remove deletes the first element equal to x (counting from the head) and
// reports whether one was found.
//
// Complexity: O(n).
func (l *CircularLinkedList[T]) Remove(x T) bool {
	if l.tail == nil {
		return false
	}
	prev := l.tail
	for i := 0; i < l.size; i++ {
		if prev.next.value == x {
			l.removeAfter(prev)
			return true
		}
		prev = prev.next
	}
	return false
}

// Josephus removes every k-th node until the list is empty and returns the
// values in elimination order. Counting starts at the head, which counts as
// 1; after a removal it restarts at the node that followed the removed one.
// Values 1..7 with k = 3 give [3 6 2 7 5 1 4]. An empty list gives an empty
// slice. ErrInvalidArgument for k < 1 (checked even when empty); the list is
// unchanged then.
//
// The ring makes this natural: we keep a pointer to the node BEFORE the next
// candidate, step k-1 times and remove the node after it.
//
// Complexity: O(n*k).
func (l *CircularLinkedList[T]) Josephus(k int) ([]T, error) {
	if k < 1 {
		return nil, fmt.Errorf("%w: josephus step %d, want k >= 1", ErrInvalidArgument, k)
	}
	order := make([]T, 0, l.size)
	prev := l.tail
	for l.size > 0 {
		for i := 1; i < k; i++ {
			prev = prev.next
		}
		order = append(order, l.removeAfter(prev))
	}
	return order, nil
}

// Size returns the number of elements.
//
// Complexity: O(1).
func (l *CircularLinkedList[T]) Size() int { return l.size }

// ToSlice returns the elements once round the ring, starting at the head
// (never nil).
//
// Complexity: O(n).
func (l *CircularLinkedList[T]) ToSlice() []T {
	out, _ := l.Cycle(l.size) // Size() is never negative, so no error
	return out
}
