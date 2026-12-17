// Package linkedlist implements a singly linked list that keeps pointers to
// both its first node (head) and its last node (tail).
//
// The tail pointer makes PushBack O(1). It does not help PopBack: in a singly
// linked list the node before the tail is only reachable by walking from the
// head, so PopBack stays O(n). A doubly linked list fixes that at the cost of
// one extra pointer per node.
//
// Author: Animesh Kumar Dubey
package linkedlist

import "errors"

// ErrEmpty is returned by operations that need at least one element.
var ErrEmpty = errors.New("linked list is empty")

// node is one link of the chain. next is nil for the last node.
type node[T any] struct {
	value T
	next  *node[T]
}

// LinkedList is a singly linked list with head and tail pointers.
//
// Invariants:
//   - size == 0  <=>  head == nil  <=>  tail == nil
//   - tail.next == nil, and tail is reachable from head.
//
// The zero value is an empty list ready to use.
type LinkedList[T comparable] struct {
	head *node[T]
	tail *node[T]
	size int
}

// New returns an empty list. It is equivalent to &LinkedList[T]{}.
func New[T comparable]() *LinkedList[T] { return &LinkedList[T]{} }

// PushFront inserts x before the first element.
//
// Complexity: O(1).
func (l *LinkedList[T]) PushFront(x T) {
	n := &node[T]{value: x, next: l.head}
	l.head = n
	if l.tail == nil { // list was empty: the new node is also the last one
		l.tail = n
	}
	l.size++
}

// PushBack appends x after the last element.
//
// Complexity: O(1), thanks to the tail pointer.
func (l *LinkedList[T]) PushBack(x T) {
	n := &node[T]{value: x}
	if l.tail == nil {
		l.head = n
	} else {
		l.tail.next = n
	}
	l.tail = n
	l.size++
}

// PopFront removes and returns the first element, or ErrEmpty.
//
// Complexity: O(1).
func (l *LinkedList[T]) PopFront() (T, error) {
	if l.head == nil {
		var zero T
		return zero, ErrEmpty
	}
	n := l.head
	l.head = n.next
	if l.head == nil { // removed the only node: keep the invariant
		l.tail = nil
	}
	l.size--
	return n.value, nil
}

// PopBack removes and returns the last element, or ErrEmpty.
//
// Complexity: O(n): the new tail has to be found by walking from the head.
func (l *LinkedList[T]) PopBack() (T, error) {
	if l.tail == nil {
		var zero T
		return zero, ErrEmpty
	}
	value := l.tail.value
	if l.head == l.tail {
		// A classic bug is forgetting this branch and leaving tail pointing
		// at a node that is no longer in the list.
		l.head, l.tail = nil, nil
	} else {
		prev := l.head
		for prev.next != l.tail {
			prev = prev.next
		}
		prev.next = nil
		l.tail = prev
	}
	l.size--
	return value, nil
}

// PeekFront returns the first element without removing it, or ErrEmpty.
//
// Complexity: O(1).
func (l *LinkedList[T]) PeekFront() (T, error) {
	if l.head == nil {
		var zero T
		return zero, ErrEmpty
	}
	return l.head.value, nil
}

// Find returns the index of the first element equal to x, or -1.
//
// Complexity: O(n).
func (l *LinkedList[T]) Find(x T) int {
	i := 0
	for n := l.head; n != nil; n = n.next {
		if n.value == x {
			return i
		}
		i++
	}
	return -1
}

// Remove deletes the first element equal to x and reports whether one was
// found.
//
// Complexity: O(n).
func (l *LinkedList[T]) Remove(x T) bool {
	var prev *node[T]
	for n := l.head; n != nil; prev, n = n, n.next {
		if n.value != x {
			continue
		}
		if prev == nil {
			l.head = n.next
		} else {
			prev.next = n.next
		}
		if n == l.tail { // removed the last node: tail moves back
			l.tail = prev
		}
		l.size--
		return true
	}
	return false
}

// Reverse reverses the list in place by flipping every next pointer.
// No node is allocated or copied.
//
// Complexity: O(n) time, O(1) extra space.
func (l *LinkedList[T]) Reverse() {
	var prev *node[T]
	cur := l.head
	// Loop invariant: prev is the head of the already reversed part and cur
	// is the head of the part still to reverse.
	for cur != nil {
		next := cur.next
		cur.next = prev
		prev, cur = cur, next
	}
	// The old head is now the last node.
	l.head, l.tail = prev, l.head
}

// Size returns the number of elements.
//
// Complexity: O(1); the count is maintained on every change.
func (l *LinkedList[T]) Size() int { return l.size }

// ToSlice returns the elements from head to tail. The result is never nil.
//
// Complexity: O(n).
func (l *LinkedList[T]) ToSlice() []T {
	out := make([]T, 0, l.size)
	for n := l.head; n != nil; n = n.next {
		out = append(out, n.value)
	}
	return out
}
