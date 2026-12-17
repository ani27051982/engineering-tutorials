// Generic doubly linked list with head and tail pointers, supporting constant-
// time end operations, index-based access, removal and in-place reversal.
//
// Author: Animesh Kumar Dubey

package linkedlist

import (
	"errors"
	"fmt"
)

// ErrIndexOutOfRange is returned by the index-based operations of
// DoublyLinkedList (Get, Insert, RemoveAt) for a negative or too large index.
// It is wrapped with the offending index, so compare with errors.Is.
var ErrIndexOutOfRange = errors.New("index out of range")

// dnode is one link of a doubly linked list: it knows both neighbours.
type dnode[T any] struct {
	value T
	prev  *dnode[T]
	next  *dnode[T]
}

// DoublyLinkedList is a linked list whose nodes point both forwards (next)
// and backwards (prev), with pointers to the first node (head), the last node
// (tail) and a size counter.
//
// The extra prev pointer is what the singly linked list lacks: PopBack and
// "remove this node" become O(1), and the list can be walked from either end.
//
// Invariants (checked by the unit tests after every operation):
//   - size == 0  <=>  head == nil  <=>  tail == nil
//   - head.prev == nil and tail.next == nil
//   - n.next.prev == n for every node n except the tail
//   - walking next from head visits size nodes and ends at tail
//
// The zero value is an empty list ready to use.
type DoublyLinkedList[T comparable] struct {
	head *dnode[T]
	tail *dnode[T]
	size int
}

// NewDoubly returns an empty doubly linked list.
func NewDoubly[T comparable]() *DoublyLinkedList[T] { return &DoublyLinkedList[T]{} }

// PushFront inserts x before the first element.
//
// Complexity: O(1).
func (l *DoublyLinkedList[T]) PushFront(x T) {
	n := &dnode[T]{value: x, next: l.head}
	if l.head == nil {
		l.tail = n // empty list: the new node is also the last one
	} else {
		l.head.prev = n
	}
	l.head = n
	l.size++
}

// PushBack appends x after the last element.
//
// Complexity: O(1).
func (l *DoublyLinkedList[T]) PushBack(x T) {
	n := &dnode[T]{value: x, prev: l.tail}
	if l.tail == nil {
		l.head = n
	} else {
		l.tail.next = n
	}
	l.tail = n
	l.size++
}

// unlink removes node n from the list in O(1) and returns its value. This is
// the operation that justifies the prev pointer: a singly linked list would
// have to walk from the head to find n's predecessor.
//
// Removing the only node sets BOTH head and tail to nil; forgetting one of
// them leaves a ghost node that to_list or to_list_reverse would still show.
func (l *DoublyLinkedList[T]) unlink(n *dnode[T]) T {
	if n.prev == nil {
		l.head = n.next
	} else {
		n.prev.next = n.next
	}
	if n.next == nil {
		l.tail = n.prev
	} else {
		n.next.prev = n.prev
	}
	n.prev, n.next = nil, nil // help the GC and catch use of a detached node
	l.size--
	return n.value
}

// PopFront removes and returns the first element, or ErrEmpty.
//
// Complexity: O(1).
func (l *DoublyLinkedList[T]) PopFront() (T, error) {
	if l.head == nil {
		var zero T
		return zero, ErrEmpty
	}
	return l.unlink(l.head), nil
}

// PopBack removes and returns the last element, or ErrEmpty.
//
// Complexity: O(1), unlike the singly linked list, because tail.prev is known.
func (l *DoublyLinkedList[T]) PopBack() (T, error) {
	if l.tail == nil {
		var zero T
		return zero, ErrEmpty
	}
	return l.unlink(l.tail), nil
}

// PeekFront returns the first element without removing it, or ErrEmpty.
//
// Complexity: O(1).
func (l *DoublyLinkedList[T]) PeekFront() (T, error) {
	if l.head == nil {
		var zero T
		return zero, ErrEmpty
	}
	return l.head.value, nil
}

// PeekBack returns the last element without removing it, or ErrEmpty.
//
// Complexity: O(1).
func (l *DoublyLinkedList[T]) PeekBack() (T, error) {
	if l.tail == nil {
		var zero T
		return zero, ErrEmpty
	}
	return l.tail.value, nil
}

// nodeAt returns the node at index i (0 <= i < size), walking from whichever
// end is nearer: at most size/2 steps instead of size.
func (l *DoublyLinkedList[T]) nodeAt(i int) *dnode[T] {
	if i < l.size/2 {
		n := l.head
		for ; i > 0; i-- {
			n = n.next
		}
		return n
	}
	n := l.tail
	for j := l.size - 1; j > i; j-- {
		n = n.prev
	}
	return n
}

// checkIndex returns ErrIndexOutOfRange unless 0 <= i < upper.
func checkIndex(i, upper int) error {
	if i < 0 || i >= upper {
		return fmt.Errorf("%w: index %d, valid range [0, %d)", ErrIndexOutOfRange, i, upper)
	}
	return nil
}

// Get returns the element at index i, or ErrIndexOutOfRange when i < 0 or
// i >= Size(). Negative indices are errors, not "from the end".
//
// Complexity: O(min(i, n-i)): the walk starts at the nearer end.
func (l *DoublyLinkedList[T]) Get(i int) (T, error) {
	if err := checkIndex(i, l.size); err != nil {
		var zero T
		return zero, err
	}
	return l.nodeAt(i).value, nil
}

// Insert puts x at index i so that afterwards Get(i) == x; the elements from
// i onwards move one place back. i == Size() appends. ErrIndexOutOfRange when
// i < 0 or i > Size(); the list is unchanged then.
//
// Complexity: O(min(i, n-i)).
func (l *DoublyLinkedList[T]) Insert(i int, x T) error {
	if err := checkIndex(i, l.size+1); err != nil {
		return err
	}
	switch {
	case i == 0:
		l.PushFront(x)
	case i == l.size:
		l.PushBack(x)
	default:
		after := l.nodeAt(i) // the node that will follow x
		n := &dnode[T]{value: x, prev: after.prev, next: after}
		after.prev.next = n
		after.prev = n // forgetting this breaks the backwards walk
		l.size++
	}
	return nil
}

// RemoveAt removes and returns the element at index i, or ErrIndexOutOfRange
// when i < 0 or i >= Size().
//
// Complexity: O(min(i, n-i)).
func (l *DoublyLinkedList[T]) RemoveAt(i int) (T, error) {
	if err := checkIndex(i, l.size); err != nil {
		var zero T
		return zero, err
	}
	return l.unlink(l.nodeAt(i)), nil
}

// Find returns the index of the first element equal to x, or -1.
//
// Complexity: O(n).
func (l *DoublyLinkedList[T]) Find(x T) int {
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
// Complexity: O(n) to find it, O(1) to unlink it.
func (l *DoublyLinkedList[T]) Remove(x T) bool {
	for n := l.head; n != nil; n = n.next {
		if n.value == x {
			l.unlink(n)
			return true
		}
	}
	return false
}

// Reverse reverses the list in place: every node swaps its prev and next
// pointers, then head and tail swap. No values move and nothing is allocated.
//
// Complexity: O(n).
func (l *DoublyLinkedList[T]) Reverse() {
	for n := l.head; n != nil; n = n.prev { // n.prev is the OLD next after the swap
		n.prev, n.next = n.next, n.prev
	}
	l.head, l.tail = l.tail, l.head
}

// Size returns the number of elements.
//
// Complexity: O(1).
func (l *DoublyLinkedList[T]) Size() int { return l.size }

// ToSlice returns the elements from head to tail (never nil).
//
// Complexity: O(n).
func (l *DoublyLinkedList[T]) ToSlice() []T {
	out := make([]T, 0, l.size)
	for n := l.head; n != nil; n = n.next {
		out = append(out, n.value)
	}
	return out
}

// ToSliceReverse returns the elements from tail to head by following the
// prev pointers (never nil). Comparing it with ToSlice is the quickest way to
// spot a broken back link.
//
// Complexity: O(n).
func (l *DoublyLinkedList[T]) ToSliceReverse() []T {
	out := make([]T, 0, l.size)
	for n := l.tail; n != nil; n = n.prev {
		out = append(out, n.value)
	}
	return out
}
